package nexus.io.tio.websocket.common;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;

/** RFC 7692, with an independent 32 KiB window for each message. */
public final class PerMessageDeflate {
  public static final String HEADER = "Sec-WebSocket-Extensions";
  public static final String PARAMETERS = "permessage-deflate; client_no_context_takeover; server_no_context_takeover";
  // Restore the sync flush, then terminate the independent stream with an empty final block.
  private static final byte[] END = {0, 0, -1, -1, 1, 0, 0, -1, -1};

  private PerMessageDeflate() {}

  public static boolean acceptsOffer(String header) {
    if (header == null) return false;
    for (String offer : header.split(",")) {
      if (supported(offer, false)) return true;
    }
    return false;
  }

  public static boolean acceptsResponse(String header) {
    return header != null && supported(header, true);
  }

  private static boolean supported(String extension, boolean response) {
    String[] parts = extension.split(";", -1);
    if (!"permessage-deflate".equals(parts[0].trim())) return false;
    Set<String> seen = new HashSet<>();
    for (int i = 1; i < parts.length; i++) {
      String parameter = parts[i].trim();
      String name = parameter.split("=", 2)[0];
      if (!seen.add(name)) return false;
      if (parameter.equals("server_no_context_takeover") || parameter.equals("client_no_context_takeover")) continue;
      // The JDK cannot negotiate a smaller compressor window. Decline unsupported offers.
      if (!response && (parameter.equals("client_max_window_bits") || parameter.equals("client_max_window_bits=15"))) continue;
      return false;
    }
    return !response || seen.contains("server_no_context_takeover");
  }

  public static boolean enabled(ChannelContext context) {
    Object session = context == null ? null : context.get();
    return session instanceof WebSocketSessionContext && ((WebSocketSessionContext) session).isPerMessageDeflate();
  }

  static byte[] compress(byte[] input) {
    Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
    try {
      deflater.setInput(input);
      byte[] out = new byte[input.length];
      int n = deflater.deflate(out, 0, out.length, Deflater.SYNC_FLUSH);
      if (n == out.length || n < 4 || !deflater.needsInput()) return null;
      return Arrays.copyOf(out, n - 4);
    } finally {
      deflater.end();
    }
  }

  static byte[] decompress(byte[] input, int max) throws TioDecodeException {
    Inflater inflater = new Inflater(true);
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[Math.min(max, 8192)];
      inflater.setInput(input);
      boolean appended = false;
      while (!inflater.finished()) {
        if (inflater.needsInput()) {
          if (appended) throw new TioDecodeException("Incomplete compressed WebSocket message");
          inflater.setInput(END);
          appended = true;
        }
        int n = inflater.inflate(buffer);
        if (n > max - out.size()) throw new WebSocketServerDecoder.MessageTooLargeException(n, out.size(), max);
        if (n == 0 && !inflater.needsInput() && !inflater.finished()) throw new TioDecodeException("Invalid DEFLATE block");
        out.write(buffer, 0, n);
      }
      if (inflater.getRemaining() != 0) throw new TioDecodeException("Unexpected data after DEFLATE stream");
      return out.toByteArray();
    } catch (DataFormatException e) {
      throw new TioDecodeException("Invalid compressed WebSocket message");
    } finally {
      inflater.end();
    }
  }
}
