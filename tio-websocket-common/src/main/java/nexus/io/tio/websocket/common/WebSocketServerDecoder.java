package nexus.io.tio.websocket.common;

import java.nio.ByteBuffer;

import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.core.utils.ByteBufferUtils;

/** @author tanyaowu */
public class WebSocketServerDecoder {
  public enum Step {
    header, remain_header, data,
  }

  public static class MessageTooLargeException extends TioDecodeException {
    private static final long serialVersionUID = 1L;

    MessageTooLargeException(long length, int previous, int max) {
      super("WebSocket message too large: frame=" + Long.toUnsignedString(length) + ", previous=" + previous + ", limit=" + max + " bytes");
    }
  }

  public static WebSocketRequest decode(ByteBuffer buf, ChannelContext context) throws TioDecodeException {
    return decode(buf, context, WebSocketPacket.MAX_BODY_LENGTH, 0);
  }

  public static WebSocketRequest decode(ByteBuffer buf, ChannelContext context, int max, int previous) throws TioDecodeException {
    return frame(buf, context, max, previous, new WebSocketRequest());
  }

  static <P extends WebSocketPacket> P frame(ByteBuffer buf, ChannelContext context, int max, int previous, P packet) throws TioDecodeException {
    int available = buf.remaining();
    if (available < 2) return waitFor(context, 2);
    int header = headerSize(buf.get(buf.position() + 1));
    if (available < header) return waitFor(context, header);
    readHeader(buf, PerMessageDeflate.enabled(context), max, previous, packet);
    boolean masked = packet.isWsHasMask();
    int length = (int) packet.getWsBodyLength();
    int frameSize = header + (masked ? 4 : 0) + length;
    if (available < frameSize) return waitFor(context, frameSize);
    byte[] mask = masked ? ByteBufferUtils.readBytes(buf, 4) : null;
    byte[] body = ByteBufferUtils.readBytes(buf, length);
    unmask(body, 0, length, mask, 0);
    packet.setWsMask(mask);
    packet.setBody(body);
    return packet;
  }

  static void unmask(byte[] target, int offset, int length, byte[] mask, int received) {
    if (mask == null) return;
    for (int i = 0; i < length; i++) target[offset + i] ^= mask[(received + i) & 3];
  }

  static int headerSize(byte second) {
    int length = second & 127;
    return length == 127 ? 10 : length == 126 ? 4 : 2;
  }

  static void readHeader(ByteBuffer buf, boolean compression, int max, int previous, WebSocketPacket packet) throws TioDecodeException {
    byte first = buf.get();
    Opcode opcode = Opcode.valueOf((byte) (first & 15));
    boolean fin = (first & 0x80) != 0;
    boolean control = (first & 8) != 0;
    if ((first & 0x30) != 0 || ((first & 0x40) != 0 && (control || opcode == Opcode.NOT_FIN || !compression))) {
      throw new TioDecodeException("Invalid WebSocket reserved bits");
    }
    byte second = buf.get();
    boolean masked = (second & 0x80) != 0;
    long length = second & 127;
    int header = headerSize(second);
    if (length == 126) length = ByteBufferUtils.readUB2WithBigEdian(buf);
    else if (length == 127) length = buf.getLong();
    if (header == 4 && length < 126 || header == 10 && length >= 0 && length <= 65535) {
      throw new TioDecodeException("Non-minimal WebSocket frame length");
    }
    if (masked) header += 4;

    // Control frames can interrupt a fragmented message without consuming its budget.
    int used = control ? 0 : previous;
    if (length < 0 || length > max - used || length > Integer.MAX_VALUE - header) {
      throw new MessageTooLargeException(length, used, max);
    }
    if (opcode == null || (control && (!fin || length > 125))) {
      throw new TioDecodeException("Invalid WebSocket frame");
    }
    packet.setWsEof(fin);
    packet.setWsHasMask(masked);
    packet.setWsOpcode(opcode);
    packet.setWsBodyLength(length);
  }

  private static <P extends WebSocketPacket> P waitFor(ChannelContext context, int bytes) {
    if (context != null) context.setPacketNeededLength(bytes);
    return null;
  }
}
