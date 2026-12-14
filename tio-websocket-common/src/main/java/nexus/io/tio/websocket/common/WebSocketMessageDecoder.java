package nexus.io.tio.websocket.common;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;

/** Both endpoints unmask and join fragments before inflating a message. */
public final class WebSocketMessageDecoder {
  private static final String PARTS = "TIO_N_F_W_P_P";

  private static class Fragments extends ByteArrayOutputStream {
    final Opcode opcode;
    final boolean compressed;

    Fragments(Opcode opcode, boolean compressed) {
      this.opcode = opcode;
      this.compressed = compressed;
    }
  }

  private WebSocketMessageDecoder() {}

  public static <P extends WebSocketPacket> P decode(ByteBuffer buffer, ChannelContext context, int max, P packet) throws TioDecodeException {
    Fragments parts = (Fragments) context.getAttribute(PARTS);
    int start = buffer.position();
    try {
      if (WebSocketServerDecoder.frame(buffer, context, max, parts == null ? 0 : parts.size(), packet) == null) return null;
      if (packet.getWsOpcode().getCode() >= 8) return packet;
      if ((packet.getWsOpcode() == Opcode.NOT_FIN) != (parts != null)) {
        throw new TioDecodeException("Invalid WebSocket continuation");
      }
      boolean compressed = (buffer.get(start) & 0x40) != 0;
      if (!packet.isWsEof() || parts != null) {
        if (parts == null) {
          parts = new Fragments(packet.getWsOpcode(), compressed);
          context.setAttribute(PARTS, parts);
        }
        parts.write(packet.getBody(), 0, packet.getBody().length);
        if (!packet.isWsEof()) return packet;
        context.setAttribute(PARTS, null);
        packet.setWsOpcode(parts.opcode);
        packet.setBody(parts.toByteArray());
        compressed = parts.compressed;
      }
      if (compressed) packet.setBody(PerMessageDeflate.decompress(packet.getBody(), max));
      packet.setWsBodyLength(packet.getBody().length);
      return packet;
    } catch (TioDecodeException e) {
      context.setAttribute(PARTS, null);
      throw e;
    }
  }
}
