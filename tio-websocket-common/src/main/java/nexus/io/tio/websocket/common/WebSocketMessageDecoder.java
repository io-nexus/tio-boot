package nexus.io.tio.websocket.common;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.function.BiConsumer;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.core.task.DecodeTask;
import nexus.io.tio.core.utils.ByteBufferUtils;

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

    // readHeader has already checked the cumulative length. Don't grow the prefix for the last frame.
    byte[] withTail(int length) {
      byte[] body = new byte[count + length];
      System.arraycopy(buf, 0, body, 0, count);
      return body;
    }
  }

  private WebSocketMessageDecoder() {}

  public static WebSocketRequest decodeRequest(ByteBuffer buffer, ChannelContext context, int max) throws TioDecodeException {
    return decodeRequest(buffer, context, max, null);
  }

  public static WebSocketRequest decodeRequest(ByteBuffer buffer, ChannelContext context, int max,
      BiConsumer<ChannelContext, WebSocketServerDecoder.MessageTooLargeException> onOverflow) throws TioDecodeException {
    int start = buffer.position();
    WebSocketRequest frame = new WebSocketRequest();
    WebSocketRequest packet = decode(buffer, context, max, frame);
    if (packet != null) return packet;
    // frame() has validated and consumed the header, but not the mask or payload.
    if (frame.getWsBodyLength() >= 1048576 && frame.isWsEof() && frame.getWsOpcode() == Opcode.TEXT
        && context.getAttribute(PARTS) == null && context.decodeTask != null) {
      if (frame.isWsHasMask() && buffer.remaining() < 4) {
        context.setPacketNeededLength(buffer.position() - start + 4);
        return null;
      }
      boolean compressed = (buffer.get(start) & 0x40) != 0;
      LargeText reader = new LargeText(frame, compressed ? max : 0, onOverflow, context);
      if (context.decodeTask.continueWith(reader)) {
        if (frame.isWsHasMask()) frame.setWsMask(ByteBufferUtils.readBytes(buffer, 4));
        return reader.read(buffer);
      }
    }
    return null;
  }

  /** Plain frames switch to the final array halfway through. Compressed blocks feed the inflater directly. */
  private static final class LargeText implements DecodeTask.PacketReader {
    private static final int BLOCK = 65536;
    private final WebSocketRequest frame;
    private final int inflateLimit;
    private final BiConsumer<ChannelContext, WebSocketServerDecoder.MessageTooLargeException> onOverflow;
    private final ChannelContext context;
    private final ArrayList<byte[]> blocks = new ArrayList<>();
    private int received;

    LargeText(WebSocketRequest frame, int inflateLimit,
        BiConsumer<ChannelContext, WebSocketServerDecoder.MessageTooLargeException> onOverflow, ChannelContext context) {
      this.frame = frame;
      this.inflateLimit = inflateLimit;
      this.onOverflow = onOverflow;
      this.context = context;
    }

    @Override public WebSocketRequest read(ByteBuffer input) throws TioDecodeException {
      int length = (int) frame.getWsBodyLength();
      byte[] body = frame.getBody();
      if (inflateLimit == 0 && body == null && input.remaining() >= length / 2 - received) {
        body = new byte[length];
        int offset = 0;
        for (byte[] block : blocks) {
          int n = Math.min(received - offset, BLOCK);
          System.arraycopy(block, 0, body, offset, n);
          offset += n;
        }
        blocks.clear();
        frame.setBody(body);
      }
      while (input.hasRemaining() && received < length) {
        int offset = body == null ? received % BLOCK : received;
        if (body == null && offset == 0) blocks.add(new byte[Math.min(BLOCK, length - received)]);
        byte[] target = body == null ? blocks.get(blocks.size() - 1) : body;
        int n = Math.min(input.remaining(), target.length - offset);
        input.get(target, offset, n);
        WebSocketServerDecoder.unmask(target, offset, n, frame.getWsMask(), received);
        received += n;
      }
      if (received != length) return null;
      if (inflateLimit != 0) {
        try {
          body = PerMessageDeflate.decompress(blocks, inflateLimit);
        } catch (WebSocketServerDecoder.MessageTooLargeException overflow) {
          // Continuations run outside the server handler's initial decode call.
          if (onOverflow == null) throw overflow;
          input.position(input.limit());
          onOverflow.accept(context, overflow);
          return null;
        }
        blocks.clear();
        frame.setBody(body);
        frame.setWsBodyLength(body.length);
      }
      return frame;
    }
  }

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
    if (!packet.isWsEof()) {
      if (parts == null) parts = new Fragments(packet.getWsOpcode(), compressed);
      parts.write(packet.getBody(), 0, packet.getBody().length);
      return parts;
    }
    if (parts != null) {
      byte[] tail = packet.getBody();
      byte[] body = parts.withTail(tail.length);
      System.arraycopy(tail, 0, body, parts.size(), tail.length);
      packet.setWsOpcode(parts.opcode);
      packet.setBody(body);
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
        int length = (int) packet.getWsBodyLength();
        boolean compressed = (bytes[0] & 0x40) != 0;
        if (compressed && packet.isWsEof() && parts == null && length >= 8192) {
          packet.setBody(decoder.decode(input, length, max));
          packet.setWsBodyLength(packet.getBody().length);
          return packet;
        }
        byte[] body;
        if (parts != null && packet.isWsEof() && packet.getWsOpcode() == Opcode.NOT_FIN) {
          body = parts.withTail(length);
          input.readFully(body, parts.size(), length);
          packet.setWsOpcode(parts.opcode);
          compressed = parts.compressed;
          parts = null;
        } else {
          body = new byte[length];
          input.readFully(body);
        }
        packet.setBody(body);
        parts = join(packet, parts, compressed, max, decoder);
      } while (!packet.isWsEof());
      return packet;
    }
  }
}
