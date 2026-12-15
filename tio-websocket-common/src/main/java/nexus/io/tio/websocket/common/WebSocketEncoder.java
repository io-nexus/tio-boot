package nexus.io.tio.websocket.common;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;
import java.util.function.IntFunction;
import nexus.io.tio.core.ChannelContext;

/** Writes every frame field explicitly so pooled storage needs no zero filling. */
final class WebSocketEncoder {
  private static final SecureRandom MASK_RANDOM = new SecureRandom();
  private WebSocketEncoder() {}

  static ByteBuffer encode(WebSocketPacket packet, boolean masked, ChannelContext context, IntFunction<ByteBuffer> allocator) {
    return encode(packet, masked, PerMessageDeflate.enabled(context), allocator);
  }

  static ByteBuffer encode(WebSocketPacket packet, boolean masked, boolean compression, IntFunction<ByteBuffer> allocator) {
    byte[] body = packet.getBody();
    byte[][] bodies = packet.getBodys();
    long length = 0;
    if (body != null) length = body.length;
    else if (bodies != null) for (byte[] part : bodies) length += part.length;
    int fin = !masked || packet.isWsEof() ? 0x80 : 0;
    if (fin != 0 && length >= 1024 && length <= Integer.MAX_VALUE - 14 && compression
        && (packet.getWsOpcode() == Opcode.TEXT || packet.getWsOpcode() == Opcode.BINARY)) {
      try (PerMessageDeflate.Chunks out = new PerMessageDeflate.Chunks()) {
        if (PerMessageDeflate.compress(body == null ? bodies : new byte[][]{body}, (int) length, out)) {
          return frame(packet, masked, fin, out.size, out, allocator);
        }
      }
    }
    return frame(packet, masked, fin, length, null, allocator);
  }

  private static ByteBuffer frame(WebSocketPacket packet, boolean masked, int fin, long length,
      PerMessageDeflate.Chunks compressed, IntFunction<ByteBuffer> allocator) {
    byte[] body = packet.getBody();
    byte[][] bodies = packet.getBodys();
    int rsv = compressed == null ? 0 : 0x40;
    int headerLength = length < 126 ? 2 : length <= 65535 ? 4 : 10;
    long frameLength = length + headerLength + (masked ? 4 : 0);
    if (frameLength > Integer.MAX_VALUE) throw new IllegalArgumentException("WebSocket frame is too large");
    ByteBuffer output = allocator.apply((int) frameLength).order(ByteOrder.BIG_ENDIAN);
    int mask = header(output, packet.getWsOpcode(), fin | rsv, length, masked);
    int offset = 0;
    if (compressed != null) {
      for (byte[] part : compressed.parts) {
        int n = Math.min(part.length, compressed.size - offset);
        writeBody(output, part, n, masked, mask, offset);
        offset += n;
      }
    } else if (body != null) writeBody(output, body, body.length, masked, mask, offset);
    else if (bodies != null) for (byte[] part : bodies) {
      writeBody(output, part, part.length, masked, mask, offset);
      offset += part.length;
    }
    return output;
  }

  static int header(ByteBuffer output, Opcode opcode, int flags, long length, boolean masked) {
    output.put((byte) (flags | (opcode.getCode() & 0x0f)));
    int maskBit = masked ? 0x80 : 0;
    if (length < 126) output.put((byte) (maskBit | (int) length));
    else if (length <= 65535) { output.put((byte) (maskBit | 126)); output.putShort((short) length); }
    else { output.put((byte) (maskBit | 127)); output.putLong(length); }
    int mask = masked ? MASK_RANDOM.nextInt() : 0;
    if (masked) output.putInt(mask);
    return mask;
  }

  static byte masked(byte value, int mask, int offset) {
    return (byte) (value ^ (mask >>> ((3 - (offset & 3)) * 8)));
  }

  private static void writeBody(ByteBuffer output, byte[] body, int length, boolean masked, int mask, int offset) {
    if (!masked) { output.put(body, 0, length); return; }
    for (int i = 0; i < length; i++) output.put(masked(body[i], mask, offset + i));
  }
}
