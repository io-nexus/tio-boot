package nexus.io.tio.websocket.server;

import static org.junit.Assert.*;
import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.Test;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.pool.EncodedBuffer;
import nexus.io.tio.http.common.*;
import nexus.io.tio.server.*;
import nexus.io.tio.websocket.common.*;
import nexus.io.tio.websocket.server.handler.IWebSocketHandler;

public class PooledWebSocketConnectionTest {
  @Test public void publishesUpgradeBeforeSending101ButNotOnRejection() throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    ws.setPerMessageDeflate(false);
    for (int status : new int[]{101, 403}) {
      ServerTioConfig config = new ServerTioConfig("upgrade-order");
      ServerChannelContext context = new ServerChannelContext(config);
      context.isVirtual = false;
      context.isClosed = false;
      WebSocketSessionContext session = new WebSocketSessionContext();
      session.setHandshakeResponse(new HttpResponse());
      context.set(session);
      StringBuilder steps = new StringBuilder();
      config.packetConverter = (packet, channel) -> {
        // A peer can send its first frame before Tio.send returns.
        assertEquals(status == 101, session.isHandshaked());
        steps.append("send");
        return null;
      };
      IWebSocketHandler handler = new Echo() {
        public HttpResponse handshake(HttpRequest r,HttpResponse p,ChannelContext x) { p.setStatus(status); return p; }
        public void onAfterHandshaked(HttpRequest r,HttpResponse p,ChannelContext x) { steps.append("/opened"); }
      };
      WebSocketRequest upgrade = new WebSocketRequest();
      upgrade.setHandShake(true);
      new WebsocketServerAioHandler(ws, handler).handler(upgrade, context);
      assertEquals(status == 101 ? "send/opened" : "send", steps.toString());
      assertEquals(status == 101, session.isHandshaked());
    }
  }

  @Test public void negotiatesOnlyCompatibleOffersAndCanBeDisabled() throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    assertTrue(ws.isPerMessageDeflate());
    assertFalse(PerMessageDeflate.acceptsOffer("permessage-deflate; server_max_window_bits=10"));
    assertFalse(PerMessageDeflate.acceptsOffer("permessage-deflate; client_max_window_bits; client_max_window_bits"));
    assertFalse(PerMessageDeflate.acceptsResponse("permessage-deflate"));
    assertFalse(PerMessageDeflate.acceptsResponse(PerMessageDeflate.PARAMETERS + ", unknown"));
    assertTrue(PerMessageDeflate.acceptsResponse(PerMessageDeflate.PARAMETERS));
    ws.setPerMessageDeflate(false);
    exchange(ws, "permessage-deflate", false, (input, output) -> {
      byte[] body = new byte[2048];
      send(output, Opcode.BINARY, true, body);
      assertArrayEquals(body, receive(input, Opcode.BINARY));
    });
  }

  @Test public void joinsCompressedFragmentsAcrossPingAndBoundsInflatedSize() throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    ws.setMaxMessageSize(1024);
    exchange(ws, "permessage-deflate; client_max_window_bits", true, (input, output) -> {
      // RFC 7692 section 7.2.3.1: Hello (raw DEFLATE, no flush tail on the wire).
      output.write(new byte[]{0x41, (byte) 0x83, 0, 0, 0, 0, (byte) 0xf2, 0x48, (byte) 0xcd});
      send(output, Opcode.PING, true, new byte[]{42});
      send(output, Opcode.NOT_FIN, true, new byte[]{(byte) 0xc9, (byte) 0xc9, 7, 0});
      assertArrayEquals(new byte[]{42}, receive(input, Opcode.PONG));
      assertEquals("Hello", new String(receive(input, Opcode.TEXT), StandardCharsets.UTF_8));
      ServerChannelContext context = compressedContext();
      try (EncodedBuffer encoded = WebSocketClientEncoder.encodeBuffer(WebSocketRequest.fromBytes(new byte[1025]), null, context)) {
        ByteBuffer bytes = encoded.buffer();
        assertEquals(0xc2, bytes.get(0) & 255);
        byte[] wire = new byte[bytes.remaining()]; bytes.get(wire); output.write(wire); output.flush();
      }
      assertClose(input);
    });
  }

  private static ServerChannelContext compressedContext() {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("compressed"));
    WebSocketSessionContext session = new WebSocketSessionContext();
    session.setPerMessageDeflate(true);
    context.set(session);
    return context;
  }

  @Test public void pooledAndHeapCompressionIsPerConnectionAndNeverMutatesBroadcast() throws Exception {
    ServerChannelContext context = compressedContext();
    byte[] original = new byte[65536];
    WebSocketResponse response = WebSocketResponse.fromBytes(original);
    try (EncodedBuffer encoded = WebSocketServerEncoder.encodeBuffer(response, null, context)) {
      ByteBuffer bytes = encoded.buffer();
      assertEquals(0xc2, bytes.get(0) & 255);
      assertTrue(bytes.remaining() < 1024);
      ByteBuffer heap = WebSocketServerEncoder.encode(response, null, context); heap.flip();
      assertEquals(heap, bytes);
      WebSocketResponse decoded = WebSocketMessageDecoder.decode(bytes, context, original.length, new WebSocketResponse());
      assertArrayEquals(original, decoded.getBody());
      assertEquals(original.length, decoded.getWsBodyLength());
    }
    assertSame(original, response.getBody());
    assertEquals(0x82, WebSocketServerEncoder.encode(response, null, null).get(0) & 255);
  }

  @Test public void rejectsInvalidReservedBitsAndCorruptDeflate() throws Exception {
    ServerChannelContext context = compressedContext();
    for (int flags : new int[]{0xc9, 0xc0, 0xa1, 0x91, 0xc1}) {
      ByteBuffer bad = ByteBuffer.wrap(new byte[]{(byte) flags, 1, -1});
      assertThrows(nexus.io.tio.core.exception.TioDecodeException.class,
          () -> WebSocketMessageDecoder.decode(bad, context, 4096, new WebSocketResponse()));
    }
    assertThrows(nexus.io.tio.core.exception.TioDecodeException.class,
        () -> WebSocketClientDecoder.decode(ByteBuffer.wrap(new byte[]{(byte) 0xc1, 0}), null));
  }

  @Test public void handshakeAndMultipleFramesReuseOneConnection() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      for (int size : new int[]{5, 126, 65536, 7, 524288}) {
        byte[] body = new byte[size]; new Random(size).nextBytes(body);
        send(output, Opcode.BINARY, true, body);
        assertArrayEquals(body, receive(input, Opcode.BINARY));
      }
    });
  }

  @Test public void pingBetweenFragmentsPreservesPayloadAndMessage() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      send(output, Opcode.TEXT, false, new byte[]{'a'});
      send(output, Opcode.PING, true, new byte[]{0, -1});
      send(output, Opcode.NOT_FIN, true, new byte[]{'b'});
      assertArrayEquals(new byte[]{0, -1}, receive(input, Opcode.PONG));
      assertArrayEquals(new byte[]{'a', 'b'}, receive(input, Opcode.TEXT));
      send(output, Opcode.PING, true, new byte[0]);
      assertEquals(0, receive(input, Opcode.PONG).length);
    });
  }

  @Test public void rejectsOversizedFrameFromHeader() throws Exception {
    assertTooLarge(524289);
  }

  @Test public void validatesPerServerLimitAndAllowsLargerFrames() throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    assertEquals(524288, ws.getMaxMessageSize());
    for (int invalid : new int[]{-1, 0, Integer.MAX_VALUE - 13, Integer.MAX_VALUE}) {
      assertThrows(IllegalArgumentException.class, () -> ws.setMaxMessageSize(invalid));
    }
    ws.setMaxMessageSize(1048576);
    exchange(ws, (input, output) -> {
      byte[] body = new byte[1048576];
      send(output, Opcode.BINARY, true, body);
      assertArrayEquals(body, receive(input, Opcode.BINARY));
      send(output, Opcode.BINARY, false, body);
      send(output, Opcode.NOT_FIN, true, new byte[0]);
      assertArrayEquals(body, receive(input, Opcode.BINARY));
    });
  }

  @Test public void waitsForEntireMaskedFrameAtNonzeroPosition() throws Exception {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("frame-wait"));
    ByteBuffer partial = ByteBuffer.allocate(20).putInt(1).putShort((short) 0x82ff).putLong(200000);
    partial.position(4);
    assertNull(WebSocketServerDecoder.decode(partial, context));
    assertEquals(Integer.valueOf(200014), context.packetNeededLength);
  }

  @Test public void largeTextDoesNotAccumulateASecondFullFrameInDirectMemory() throws Exception {
    largeText(false);
  }

  @Test public void largeCompressedTextReleasesInputAndHonorsInflatedLimit() throws Exception {
    largeText(true);
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    ws.setMaxMessageSize(2 * 1024 * 1024);
    exchange(ws, "permessage-deflate", true, (input, output) -> {
      byte[] data = new byte[ws.getMaxMessageSize() + 1];
      new Random(52).nextBytes(data);
      java.util.Arrays.fill(data, 1500000, data.length, (byte) 'x');
      byte[] compressed = compressedText(data);
      assertTrue(compressed.length > 1048576 && compressed.length < ws.getMaxMessageSize());
      output.write(compressed);
      output.flush();
      assertClose(input);
    });
  }

  private static byte[] compressedText(byte[] data) {
    WebSocketRequest request = WebSocketRequest.fromBytes(data);
    request.setWsOpcode(Opcode.TEXT);
    try (EncodedBuffer encoded = WebSocketClientEncoder.encodeBuffer(request, null, compressedContext())) {
      ByteBuffer buffer = encoded.buffer();
      assertEquals(0xc1, buffer.get(0) & 255);
      byte[] wire = new byte[buffer.remaining()];
      buffer.get(wire);
      return wire;
    }
  }

  private void largeText(boolean compressed) throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    ws.setMaxMessageSize(2 * 1024 * 1024);
    ServerTioConfig config = new ServerTioConfig("large-text");
    java.util.List<WebSocketRequest> frames = new java.util.ArrayList<>();
    config.setServerAioHandler(new WebsocketServerAioHandler(ws, new Echo() {
      public Object onTextFrame(WebSocketRequest r, ChannelContext x) { frames.add(r); return null; }
      public Object onText(WebSocketRequest r, String s, ChannelContext x) { fail("unexpected eager text"); return null; }
    }));
    config.init();
    ServerChannelContext context = new ServerChannelContext(config);
    context.setClientNode(new nexus.io.tio.core.Node("127.0.0.1", 1234));
    context.setClosed(false);
    new nexus.io.tio.core.ReadCompletionHandler(context);
    WebSocketSessionContext session = new WebSocketSessionContext();
    session.setHandshaked(true);
    session.setPerMessageDeflate(compressed);
    context.set(session);
    java.lang.reflect.Field field = context.decodeTask.getClass().getDeclaredField("accumulation");
    field.setAccessible(true);
    byte[] text = new byte[compressed ? ws.getMaxMessageSize() : 1048576 + 103];
    if (compressed) {
      Random random = new Random(9);
      for (int i = 0; i < text.length; i++) text[i] = (byte) ('a' + random.nextInt(26));
    } else java.util.Arrays.fill(text, (byte) 'x');
    byte[] unicode = "中文😀".getBytes(StandardCharsets.UTF_8);
    System.arraycopy(unicode, 0, text, 65534, unicode.length);
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    if (compressed) wire.write(compressedText(text));
    else send(wire, Opcode.TEXT, true, text);
    int firstSize = wire.size();
    assertTrue(firstSize > 1048576);
    send(wire, Opcode.TEXT, true, new byte[]{'z'});
    byte[] bytes = wire.toByteArray();
    for (int offset = 0; offset < bytes.length;) {
      int n = Math.min(offset < 14 ? 1 : 8191, bytes.length - offset);
      context.decodeTask.decode(context, ByteBuffer.wrap(bytes, offset, n));
      java.util.Arrays.fill(bytes, offset, offset + n, (byte) 0);
      offset += n;
      if (offset > 16384 && offset < firstSize) assertNull(field.get(context.decodeTask));
    }
    assertEquals(2, frames.size());
    java.lang.reflect.Field decoded = WebSocketPacket.class.getDeclaredField("wsBodyText");
    decoded.setAccessible(true);
    assertNull(decoded.get(frames.get(0)));
    assertNull(decoded.get(frames.get(1)));
    assertArrayEquals(text, frames.get(0).getBody());
    assertEquals(new String(text, StandardCharsets.UTF_8), frames.get(0).getWsBodyText());
    assertSame(frames.get(0).getWsBodyText(), frames.get(0).getWsBodyText());
    assertEquals(firstSize, frames.get(0).getByteCount());
    assertEquals("z", frames.get(1).getWsBodyText());
    assertEquals(bytes.length - firstSize, frames.get(1).getByteCount());

    java.lang.reflect.Field pending = context.decodeTask.getClass().getDeclaredField("pending");
    pending.setAccessible(true);
    assertNull(pending.get(context.decodeTask));
    context.decodeTask.decode(context, ByteBuffer.wrap(wire.toByteArray(), 0, 600000));
    assertNotNull(pending.get(context.decodeTask));
    context.decodeTask.close();
    assertNull(pending.get(context.decodeTask));
    assertEquals(2, frames.size());
  }

  @Test public void doesNotTruncateLongLength() throws Exception {
    assertTooLarge((1L << 32) + 1);
    assertTooLarge(Long.MIN_VALUE);
  }

  private void assertTooLarge(long length) throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      output.write(ByteBuffer.allocate(15).putShort((short) 0x82ff).putLong(length).array());
      assertClose(input);
    });
  }

  @Test public void limitsTotalFragmentPayload() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      send(output, Opcode.BINARY, false, new byte[524288]);
      send(output, Opcode.NOT_FIN, true, new byte[]{1});
      assertClose(input);
    });
  }

  private static void assertClose(DataInputStream input) throws IOException {
    byte[] close = receive(input, Opcode.CLOSE);
    assertEquals(1009, ByteBuffer.wrap(close).getShort());
    assertTrue(close.length > 2);
    assertEquals(-1, input.read());
  }

  private static void send(OutputStream output, Opcode opcode, boolean fin, byte[] body) throws IOException {
    WebSocketPacket packet = new WebSocketPacket(body);
    packet.setWsOpcode(opcode); packet.setWsEof(fin);
    try (EncodedBuffer encoded = WebSocketClientEncoder.encodeBuffer(packet, null, null)) {
      ByteBuffer bytes = encoded.buffer(); byte[] wire = new byte[bytes.remaining()]; bytes.get(wire); output.write(wire); output.flush();
    }
  }

  private static byte[] receive(DataInputStream input, Opcode opcode) throws IOException {
    assertEquals(0x80 | opcode.getCode(), input.readUnsignedByte());
    int length = input.readUnsignedByte(); assertEquals(0, length & 128);
    long actual = length == 126 ? input.readUnsignedShort() : length == 127 ? input.readLong() : length;
    byte[] received = new byte[(int) actual]; input.readFully(received); return received;
  }

  private interface Exchange {
    void run(DataInputStream input, OutputStream output) throws Exception;
  }

  private void exchange(WebsocketServerConfig ws, Exchange exchange) throws Exception {
    exchange(ws, null, false, exchange);
  }

  private static class Echo implements IWebSocketHandler {
    public HttpResponse handshake(HttpRequest r,HttpResponse p,ChannelContext x) { return p; }
    public void onAfterHandshaked(HttpRequest r,HttpResponse p,ChannelContext x) {}
    public Object onBytes(WebSocketRequest r,byte[] b,ChannelContext x) { return b; }
    public Object onText(WebSocketRequest r,String s,ChannelContext x) { return s; }
    public Object onClose(WebSocketRequest r,byte[] b,ChannelContext x) { return null; }
  }

  private void exchange(WebsocketServerConfig ws, String offer, boolean negotiated, Exchange exchange) throws Exception {
    ServerTioConfig config = new ServerTioConfig("pooled-websocket-test");
    config.setWorkerThreads(1); config.heartbeatTimeout = 0;
    config.setServerAioHandler(new WebsocketServerAioHandler(ws, new Echo()));
    config.setServerAioListener(new WebSocketServerAioListener());
    TioServer server = new TioServer(config); server.start("127.0.0.1", 0);
    try (Socket socket = new Socket()) {
      socket.connect(server.getServerSocketChannel().getLocalAddress()); socket.setSoTimeout(5000);
      OutputStream output = socket.getOutputStream(); DataInputStream input = new DataInputStream(socket.getInputStream());
      output.write(("GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
          + (offer == null ? "" : "Sec-WebSocket-Extensions: " + offer + "\r\n")
          + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      output.flush(); assertTrue(line(input).contains(" 101 "));
      boolean accepted = false;
      for (String header; !(header = line(input)).isEmpty();) {
        if (header.toLowerCase().startsWith("sec-websocket-extensions:")) {
          assertEquals(PerMessageDeflate.PARAMETERS, header.substring(header.indexOf(':') + 1).trim());
          accepted = true;
        }
      }
      assertEquals(negotiated, accepted);
      exchange.run(input, output);
    } finally { server.stop(); }
  }
  private static String line(InputStream input) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int n; (n = input.read()) != '\n';) {
      if (n < 0) throw new EOFException(); if (n != '\r') bytes.write(n);
      if (bytes.size() > 8192) throw new IOException("Unexpected response header size");
    }
    return bytes.toString("US-ASCII");
  }
}
