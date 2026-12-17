package nexus.io.tio.websocket.common;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.core.pool.ByteArrayPool;

/** RFC 7692. Encoders always use an independent 32 KiB window for each message. */
public final class PerMessageDeflate {
  public static final String HEADER = "Sec-WebSocket-Extensions";
  public static final String PARAMETERS = "permessage-deflate; client_no_context_takeover; server_no_context_takeover";
  // Restore the sync flush, then terminate the independent stream with an empty final block.
  private static final byte[] END = {0, 0, -1, -1, 1, 0, 0, -1, -1};
  private static final int REPLAY_THRESHOLD = 1048576;
  private static final int STREAM_RATIO = 32;

  private PerMessageDeflate() {}

  public static boolean acceptsOffer(String header) {
    if (header == null) return false;
    for (String offer : header.split(",")) {
      if (supported(offer, false)) return true;
    }
    return false;
  }

  public static boolean acceptsResponse(String header) {
    return header != null && supported(header, true) && header.contains("server_no_context_takeover");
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
    return true;
  }

  public static boolean enabled(ChannelContext context) {
    Object session = context == null ? null : context.get();
    return session instanceof WebSocketSessionContext && ((WebSocketSessionContext) session).isPerMessageDeflate();
  }

  // Only the last block can be partial. Don't reserve an input-sized array for highly compressible messages.
  static final class Chunks implements AutoCloseable {
    private static final ByteArrayPool SMALL = new ByteArrayPool(512, 16);
    private static final int BLOCK = ByteArrayPool.BLOCKS.size();
    final ArrayList<byte[]> parts = new ArrayList<>();
    int size;
    private byte[] current;
    private int used;
    private long retain = Long.MAX_VALUE;
    private boolean counting;

    private byte[] writable(int limit) {
      if (current == null || used == current.length) {
        if (size >= retain) {
          counting = true;
          used = 0;
          return current;
        }
        // At the inflate limit, probe one byte to distinguish EOF from overflow.
        int length = Math.max(1, Math.min(BLOCK, limit - size));
        if (length == BLOCK) current = ByteArrayPool.BLOCKS.acquire();
        else if (length == SMALL.size()) current = SMALL.acquire();
        else current = new byte[length];
        parts.add(current);
        used = 0;
      }
      return current;
    }

    private void advance(int n) {
      used += n;
      size += n;
    }

    private byte[] toArray() {
      // Transfer ownership: a returned message must never be cleared or reused.
      if (size == parts.get(0).length) return parts.remove(0);
      byte[] body = new byte[size];
      int offset = 0;
      for (byte[] part : parts) {
        int n = Math.min(part.length, size - offset);
        System.arraycopy(part, 0, body, offset, n);
        offset += n;
      }
      return body;
    }

    @Override public void close() {
      for (byte[] part : parts) {
        if (part.length == BLOCK) ByteArrayPool.BLOCKS.release(part);
        else if (part.length == SMALL.size()) SMALL.release(part);
      }
      parts.clear();
    }
  }

  static boolean compress(byte[][] inputs, int length, Chunks out) {
    Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
    try {
      for (int i = 0; i < inputs.length; i++) {
        deflater.setInput(inputs[i]);
        if (!compressPart(deflater, length, out, i == inputs.length - 1)) return false;
      }
      return inputs.length != 0;
    } finally {
      deflater.end();
    }
  }

  static boolean compressPart(Deflater deflater, int length, Chunks out, boolean last) {
    int flush = last ? Deflater.SYNC_FLUSH : Deflater.NO_FLUSH;
    do {
      byte[] buffer = out.writable(length);
      out.advance(deflater.deflate(buffer, out.used, buffer.length - out.used, flush));
      if (out.size >= length) return false;
    } while (!deflater.needsInput() || (last && out.used == out.current.length));
    if (!last) return true;
    if (out.size < 4) return false;
    out.size -= 4; // Omit the sync-flush suffix even if it spans chunks.
    return true;
  }

  /** One reader per connection. Only the peer's compressed messages advance the dictionary. */
  public static final class ClientDecoder implements AutoCloseable {
    private final boolean takeover;
    private final Inflater inflater;

    public ClientDecoder(String response) throws TioDecodeException {
      if (response == null || !supported(response, true)) throw new TioDecodeException("Unsupported WebSocket extension");
      takeover = !response.contains("server_no_context_takeover");
      inflater = new Inflater(true);
    }

    public byte[] decode(byte[] input, int max) throws TioDecodeException {
      if (!takeover || inflater.finished()) inflater.reset();
      return inflate(inflater, input, null, max, takeover);
    }

    // ClientReader validated the wire length. Drain each block before reusing it for the next read.
    byte[] decode(DataInputStream input, int length, int max) throws IOException, TioDecodeException {
      if (!takeover || inflater.finished()) inflater.reset();
      ByteArrayPool pool = length <= Chunks.SMALL.size() ? Chunks.SMALL : ByteArrayPool.BLOCKS;
      byte[] block = pool.acquire();
      byte[] replay = null;
      int size;
      try (Chunks out = new Chunks()) {
        // A stream costs an extra wire copy. Avoid replaying mixed messages with a repetitive prefix.
        long retain = Math.max(REPLAY_THRESHOLD, (long) STREAM_RATIO * length);
        if (!takeover && length <= REPLAY_THRESHOLD && max > retain) out.retain = retain;
        int offset = 0;
        while (offset < length) {
          int n = Math.min(block.length, length - offset);
          input.readFully(block, 0, n);
          inflatePart(inflater, block, n, out, max);
          // Only keep compressed bytes if the first block alone already covers their cost.
          if (offset == 0 && n < length && out.retain != Long.MAX_VALUE) {
            if (out.size >= Math.max(length, STREAM_RATIO * n)) replay = new byte[length];
            else out.retain = Long.MAX_VALUE;
          }
          if (replay != null) System.arraycopy(block, 0, replay, offset, n);
          offset += n;
        }
        finish(inflater, out, max, takeover);
        if (!out.counting) return out.toArray();
        // Single-block input is still intact. Copy only if a second pass is actually needed.
        if (length <= block.length) replay = Arrays.copyOf(block, length);
        size = out.size;
      } finally {
        pool.release(block);
      }
      return inflateExact(inflater, replay, null, size);
    }

    @Override public void close() { inflater.end(); }
  }

  static byte[] decompress(byte[] input, int max) throws TioDecodeException {
    return decompress(input, null, max);
  }

  // Takes ownership of the server's mutable wire blocks, including on a decode error.
  static byte[] decompress(List<byte[]> blocks, int max) throws TioDecodeException {
    try {
      return decompress(null, blocks, max);
    } finally {
      blocks.clear();
    }
  }

  private static byte[] decompress(byte[] input, List<byte[]> blocks, int max) throws TioDecodeException {
    Inflater inflater = new Inflater(true);
    try {
      return inflate(inflater, input, blocks, max, false);
    } finally {
      inflater.end();
    }
  }

  private static byte[] inflate(Inflater inflater, byte[] input, List<byte[]> blocks, int max, boolean takeover) throws TioDecodeException {
    int length;
    try (Chunks out = new Chunks()) {
      // Only independent, replayable input can trade a second pass for a smaller peak.
      // Keep one pass for small messages and ordinary expansion.
      if (!takeover) {
        long wire = 0;
        if (blocks == null) wire = input.length;
        else for (byte[] block : blocks) wire += block.length;
        long retain = Math.max(REPLAY_THRESHOLD, 8 * wire);
        if (retain < max) out.retain = retain;
      }
      inflateInput(inflater, input, blocks, out, max);
      finish(inflater, out, max, takeover);
      if (!out.counting) {
        if (blocks != null) blocks.clear();
        return out.toArray();
      }
      length = out.size;
    }
    return inflateExact(inflater, input, blocks, length);
  }

  private static void inflateInput(Inflater inflater, byte[] input, List<byte[]> blocks, Chunks out, int max) throws TioDecodeException {
    if (blocks == null) {
      inflatePart(inflater, input, input.length, out, max);
      return;
    }
    // Keep the wire blocks only while a replay can still avoid joining the expanded message.
    long retain = out.retain;
    for (int i = 0; i < blocks.size(); i++) {
      byte[] block = retain == Long.MAX_VALUE ? blocks.set(i, null) : blocks.get(i);
      // A dense prefix can hide an extremely repetitive tail. Once past halfway, don't
      // retain several MiB from a single block just to rediscover that we need a replay.
      if (out.retain != Long.MAX_VALUE && i >= blocks.size() / 2) {
        long burst = Math.max(REPLAY_THRESHOLD, (long) STREAM_RATIO * block.length);
        out.retain = Math.min(out.retain, out.size + burst);
      }
      inflatePart(inflater, block, block.length, out, max);
      if (!out.counting) out.retain = retain;
    }
  }

  private static byte[] inflateExact(Inflater inflater, byte[] input, List<byte[]> blocks, int length) throws TioDecodeException {
    // The first pass validated the stream and enforced max. Inflate straight into the owned result.
    inflater.reset();
    try (Chunks out = new Chunks()) {
      out.current = new byte[length];
      out.parts.add(out.current);
      inflateInput(inflater, input, blocks, out, length);
      finish(inflater, out, length, false);
      return out.toArray();
    }
  }

  private static void finish(Inflater inflater, Chunks out, int max, boolean takeover) throws TioDecodeException {
    // SYNC_FLUSH only: a final block would discard the dictionary for the next message.
    if (!inflater.finished()) inflatePart(inflater, END, takeover ? 4 : END.length, out, max);
    if (!takeover && !inflater.finished()) throw new TioDecodeException("Incomplete compressed WebSocket message");
  }

  private static void inflatePart(Inflater inflater, byte[] input, int length, Chunks out, int max) throws TioDecodeException {
    if (inflater.finished()) throw new TioDecodeException("Unexpected data after DEFLATE stream");
    inflater.setInput(input, 0, length);
    try {
      while (!inflater.needsInput() && !inflater.finished()) {
        // Small streaming deltas need not allocate an 8 KiB block. Grow normally after the first block.
        byte[] buffer = out.writable(out.size == 0 && length < Chunks.SMALL.size() ? Math.min(Chunks.SMALL.size(), max) : max);
        int n = inflater.inflate(buffer, out.used, buffer.length - out.used);
        if (n > max - out.size) throw new WebSocketServerDecoder.MessageTooLargeException(n, out.size, max);
        if (n == 0 && !inflater.needsInput() && !inflater.finished()) throw new TioDecodeException("Invalid DEFLATE block");
        out.advance(n);
      }
      if (inflater.getRemaining() != 0) throw new TioDecodeException("Unexpected data after DEFLATE stream");
    } catch (DataFormatException e) {
      throw new TioDecodeException("Invalid compressed WebSocket message");
    }
  }
}
