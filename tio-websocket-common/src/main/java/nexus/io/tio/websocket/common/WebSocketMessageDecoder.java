package nexus.io.tio.websocket.common;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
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
      Fragments next = join(packet, parts, (buffer.get(start) & 0x40) != 0, max, null);
      if (next != parts) context.setAttribute(PARTS, next);
      return packet;
    } catch (TioDecodeException e) {
      context.setAttribute(PARTS, null);
      throw e;
    }
  }

  private static Fragments join(WebSocketPacket packet, Fragments parts, boolean compressed, int max,
      PerMessageDeflate.ClientDecoder decoder) throws TioDecodeException {
    if (packet.getWsOpcode().getCode() >= 8) return parts;
    if ((packet.getWsOpcode() == Opcode.NOT_FIN) != (parts != null)) {
      throw new TioDecodeException("Invalid WebSocket continuation");
    }
    if (!packet.isWsEof() || parts != null) {
      if (parts == null) parts = new Fragments(packet.getWsOpcode(), compressed);
      parts.write(packet.getBody(), 0, packet.getBody().length);
      if (!packet.isWsEof()) return parts;
      packet.setWsOpcode(parts.opcode);
      packet.setBody(parts.toByteArray());
      compressed = parts.compressed;
    }
    if (compressed) {
      byte[] body = packet.getBody();
      packet.setBody(decoder == null ? PerMessageDeflate.decompress(body, max) : decoder.decode(body, max));
    }
    packet.setWsBodyLength(packet.getBody().length);
    return null;
  }

  /** Pull one complete message or interleaved control frame. Read directly into the owned payload. */
  public static final class ClientReader {
    private final ByteBuffer header = ByteBuffer.allocate(10);
    private Fragments parts;

    public WebSocketPacket read(DataInputStream input, int max, PerMessageDeflate.ClientDecoder decoder) throws IOException, TioDecodeException {
      WebSocketPacket packet = new WebSocketPacket();
      do {
        byte[] bytes = header.array();
        input.readFully(bytes, 0, 2);
        if ((bytes[1] & 128) != 0) throw new TioDecodeException("Masked frame from WebSocket server");
        input.readFully(bytes, 2, WebSocketServerDecoder.headerSize(bytes[1]) - 2);
        header.rewind();
        WebSocketServerDecoder.readHeader(header, decoder != null, max, parts == null ? 0 : parts.size(), packet);
        byte[] body = new byte[(int) packet.getWsBodyLength()];
        input.readFully(body);
        packet.setBody(body);
        parts = join(packet, parts, (bytes[0] & 0x40) != 0, max, decoder);
      } while (!packet.isWsEof());
      return packet;
    }
  }
}
