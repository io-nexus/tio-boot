package nexus.io.tio.websocket.client;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import nexus.io.tio.utils.digest.Sha1Utils;

/** HTTP upgrade and CONNECT stop at the end of the headers, even when the first frame follows immediately. */
final class WebSocketHandshake {
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int LIMIT = 65536;
  final Map<String, String> headers = new LinkedHashMap<>();
  final int status;
  private int remaining = LIMIT;
  private long deadline;

  static String newKey() {
    byte[] nonce = new byte[16];
    RANDOM.nextBytes(nonce);
    return Base64.getEncoder().encodeToString(nonce);
  }

  static String accept(String key) {
    return Base64.getEncoder().encodeToString(Sha1Utils.digest(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"));
  }

  static boolean contains(String value, String token) {
    if (value != null) for (String part : value.split(",")) if (token.equalsIgnoreCase(part.trim())) return true;
    return false;
  }

  WebSocketHandshake(InputStream in) throws IOException {
    String first = line(in);
    if (!first.matches("HTTP/1\\.[01] [1-5][0-9]{2}( .*)?")) throw new ProtocolException("Invalid HTTP status line");
    status = Integer.parseInt(first.substring(9, 12));
    for (String row; !(row = line(in)).isEmpty();) {
      int colon = row.indexOf(':');
      if (colon <= 0) throw new ProtocolException("Invalid HTTP header");
      String name = row.substring(0, colon).toLowerCase(Locale.ROOT);
      headers.merge(name, row.substring(colon + 1).trim(), (a, b) -> a + ", " + b);
    }
  }

  private String line(InputStream in) throws IOException {
    StringBuilder text = new StringBuilder();
    while (--remaining >= 0) {
      if (deadline != 0 && System.nanoTime() - deadline >= 0) throw new SocketTimeoutException();
      int c = in.read();
      if (c < 0) throw new EOFException();
      if (c == '\n' && text.length() > 0 && text.charAt(text.length() - 1) == '\r') return text.substring(0, text.length() - 1);
      text.append((char) c);
    }
    throw new ProtocolException("HTTP headers too large");
  }

  // A non-101 status is useful even if the server never terminates its error body.
  String rejection(Socket socket, InputStream in) {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
    boolean chunked = contains(headers.get("transfer-encoding"), "chunked");
    try {
      socket.setSoTimeout(200);
      byte[] buffer = new byte[4096];
      do {
        long left = chunked ? Long.parseLong(line(in).split(";", 2)[0].trim(), 16)
            : Long.parseLong(headers.getOrDefault("content-length", Integer.toString(LIMIT)));
        if (left <= 0) break;
        while (left > 0 && body.size() < LIMIT && System.nanoTime() - deadline < 0) {
          int size = (int) Math.min(Math.min(left, buffer.length), LIMIT - body.size());
          int count = in.read(buffer, 0, size);
          if (count < 0) return new String(body.toByteArray(), StandardCharsets.UTF_8);
          body.write(buffer, 0, count);
          left -= count;
        }
      } while (chunked && body.size() < LIMIT && line(in).isEmpty());
    } catch (IOException | NumberFormatException incomplete) {
      // Preserve the status, headers and bytes already received.
    }
    return new String(body.toByteArray(), StandardCharsets.UTF_8);
  }
}
