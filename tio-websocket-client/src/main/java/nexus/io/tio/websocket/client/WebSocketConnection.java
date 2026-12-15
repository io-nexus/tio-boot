package nexus.io.tio.websocket.client;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.websocket.common.Opcode;
import nexus.io.tio.websocket.common.PerMessageDeflate;
import nexus.io.tio.websocket.common.WebSocketClientEncoder;
import nexus.io.tio.websocket.common.WebSocketMessageDecoder;
import nexus.io.tio.websocket.common.WebSocketPacket;
import nexus.io.tio.websocket.common.WebSocketText;

/** Single-use, pull-based connection. The caller owns the read loop; no thread pool or reconnects. */
public final class WebSocketConnection implements Closeable {
  private static final Pattern NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+"),
      INVALID_VALUE = Pattern.compile("[\\x00-\\x08\\x0a-\\x1f\\x7f]");
  private final WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
  private final ReentrantLock writes = new ReentrantLock();
  private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder();
  private final CharBuffer scratch = CharBuffer.allocate(512);
  private final Proxy proxy;
  private final Socket raw;
  private final int maxMessageSize;
  private DataInputStream in;
  private OutputStream out;
  private PerMessageDeflate.ClientDecoder decoder;

  public WebSocketConnection(Proxy proxy, int maxMessageSize) {
    if (maxMessageSize <= 0) throw new IllegalArgumentException("Invalid message size");
    this.maxMessageSize = maxMessageSize;
    this.proxy = proxy;
    raw = new Socket(proxy.type() == Proxy.Type.SOCKS ? proxy : Proxy.NO_PROXY);
  }

  public static final class Upgrade {
    public final int status;
    public final Map<String, String> headers;
    public final String body;

    private Upgrade(WebSocketHandshake response, String body) {
      this.status = response.status;
      this.headers = Collections.unmodifiableMap(response.headers);
      this.body = body;
    }
  }

  /** The rejection predicate can skip reading an HTTP error body when the status alone is conclusive. */
  public Upgrade connect(URI uri, Map<String, String> headers, String proxyAuthorization, boolean compression,
      IntPredicate skipBody) throws IOException, TioDecodeException {
    boolean tls = "wss".equalsIgnoreCase(uri.getScheme());
    if ((!tls && !"ws".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null || uri.getRawUserInfo() != null
        || uri.getRawFragment() != null) throw new IllegalArgumentException("Invalid WebSocket URI");
    int port = uri.getPort() < 0 ? (tls ? 443 : 80) : uri.getPort();
    String host = uri.getHost();
    if (host.startsWith("[")) host = host.substring(1, host.length() - 1);
    Socket socket = open(host, port, uri.getHost() + ":" + port, proxyAuthorization, tls);
    in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
    out = socket.getOutputStream();
    String path = uri.getRawPath();
    if (path.isEmpty()) path = "/";
    if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
    String key = WebSocketHandshake.newKey();
    StringBuilder request = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: ").append(uri.getRawAuthority())
        .append("\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: ").append(key).append("\r\n");
    if (compression) request.append(PerMessageDeflate.HEADER).append(": ").append(PerMessageDeflate.PARAMETERS).append("\r\n");
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      String name = entry.getKey().toLowerCase(Locale.ROOT);
      if (name.startsWith("sec-websocket-") || name.startsWith("proxy-") || name.equals("host") || name.equals("connection")
          || name.equals("upgrade") || name.equals("content-length") || name.equals("transfer-encoding")) continue;
      header(request, entry.getKey(), entry.getValue());
    }
    sendHeaders(out, request);
    WebSocketHandshake response = new WebSocketHandshake(in);
    if (response.status != 101) {
      return new Upgrade(response, skipBody.test(response.status) ? "" : response.rejection(socket, in));
    }
    if (!WebSocketHandshake.contains(response.headers.get("connection"), "Upgrade")
        || !"websocket".equalsIgnoreCase(response.headers.get("upgrade"))
        || !WebSocketHandshake.accept(key).equals(response.headers.get("sec-websocket-accept"))
        || response.headers.containsKey("sec-websocket-protocol")) throw new ProtocolException("Invalid WebSocket upgrade");
    String extension = response.headers.get("sec-websocket-extensions");
    if (extension != null) {
      if (!compression) throw new ProtocolException("Unsolicited WebSocket extension");
      decoder = new PerMessageDeflate.ClientDecoder(extension);
    }
    socket.setSoTimeout(0);
    return new Upgrade(response, "");
  }

  private Socket open(String host, int port, String authority, String authorization, boolean tls) throws IOException {
    raw.setTcpNoDelay(true);
    raw.setSoTimeout(30000);
    if (proxy.type() == Proxy.Type.HTTP) {
      raw.connect(proxy.address(), 20000);
      StringBuilder tunnel = new StringBuilder("CONNECT ").append(authority).append(" HTTP/1.1\r\nHost: ").append(authority).append("\r\n");
      if (authorization != null) header(tunnel, "Proxy-Authorization", authorization);
      sendHeaders(raw.getOutputStream(), tunnel);
      if (new WebSocketHandshake(raw.getInputStream()).status != 200) throw new ProtocolException("HTTP CONNECT refused");
    } else {
      raw.connect(proxy.type() == Proxy.Type.SOCKS ? InetSocketAddress.createUnresolved(host, port) : new InetSocketAddress(host, port), 20000);
    }
    if (!tls) return raw;
    SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
    SSLSocket secure = (SSLSocket) factory.createSocket(raw, host, port, true);
    SSLParameters parameters = secure.getSSLParameters();
    parameters.setEndpointIdentificationAlgorithm("HTTPS");
    secure.setSSLParameters(parameters);
    secure.startHandshake();
    return secure;
  }

  private static void header(StringBuilder buffer, String name, String value) throws ProtocolException {
    if (!NAME.matcher(name).matches() || INVALID_VALUE.matcher(value).find()) throw new ProtocolException("Invalid HTTP header");
    buffer.append(name).append(": ").append(value).append("\r\n");
  }

  private static void sendHeaders(OutputStream stream, StringBuilder request) throws IOException {
    stream.write(request.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
    stream.flush();
  }

  /** Returns null on a peer close. Ping/pong frames never escape into the application. */
  public WebSocketPacket read() throws IOException, TioDecodeException {
    for (;;) {
      WebSocketPacket packet = reader.read(in, maxMessageSize, decoder);
      byte[] body = packet.getBody();
      switch (packet.getWsOpcode()) {
        case PING: write(Opcode.PONG, body); break;
        case PONG: break;
        case CLOSE:
          if (body.length == 1) throw new ProtocolException("Incomplete close code");
          if (body.length >= 2) {
            int code = (body[0] & 255) << 8 | (body[1] & 255);
            if (code < 1000 || code == 1004 || code == 1005 || code == 1006 || (code > 1014 && code < 3000) || code >= 5000)
              throw new ProtocolException("Invalid close code");
            validateText(body, 2);
          }
          write(Opcode.CLOSE, body);
          return null;
        case TEXT: validateText(body, 0); return packet;
        case BINARY: return packet;
        default: throw new ProtocolException("Unexpected WebSocket opcode");
      }
    }
  }

  private void validateText(byte[] body, int start) throws IOException {
    ByteBuffer bytes = ByteBuffer.wrap(body, start, body.length - start);
    utf8.reset();
    CoderResult result;
    do {
      scratch.clear();
      result = utf8.decode(bytes, scratch, true);
    } while (result.isOverflow());
    if (result.isError()) result.throwException();
  }

  public void send(byte[] body, boolean binary) throws IOException {
    write(binary ? Opcode.BINARY : Opcode.TEXT, body);
  }

  public void send(WebSocketText text) throws IOException {
    writes.lock();
    try {
      text.writeClientFrame(out, decoder != null);
      out.flush();
    } finally {
      writes.unlock();
    }
  }

  private void write(Opcode opcode, byte[] body) throws IOException {
    WebSocketPacket packet = new WebSocketPacket(body);
    packet.setWsEof(true);
    packet.setWsOpcode(opcode);
    ByteBuffer frame = WebSocketClientEncoder.encode(packet, decoder != null);
    writes.lock();
    try {
      out.write(frame.array(), 0, frame.position());
      out.flush();
    } finally {
      writes.unlock();
    }
  }

  /** May be called by another thread during connect, TLS negotiation, read or write. */
  public void cancel() {
    try { raw.close(); } catch (IOException ignored) { }
  }

  @Override public void close() {
    cancel();
    if (decoder != null) decoder.close();
  }
}
