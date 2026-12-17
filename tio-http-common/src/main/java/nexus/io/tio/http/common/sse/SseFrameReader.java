package nexus.io.tio.http.common.sse;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import nexus.io.tio.core.pool.ByteArrayPool;
import nexus.io.tio.http.common.encoder.ChunkEncoder;

/** Reads raw SSE frames without decoding fields, comments or UTF-8. */
public final class SseFrameReader implements Closeable {
  private static final int BLOCK_SIZE = ByteArrayPool.BLOCKS.size();
  private final InputStream source;
  private final int maximum;
  private byte[] buffer = ByteArrayPool.BLOCKS.acquire();
  private int start;
  private int end;
  private boolean eof;
  private volatile boolean closed;

  public SseFrameReader(InputStream source, int maximum) {
    this.source = source;
    this.maximum = maximum;
  }

  /** Returns one owned frame including its LF or CRLF blank line, or a final unterminated frame before null. */
  public byte[] nextFrame() throws IOException {
    return nextFrame(null, false);
  }

  /** An owned HTTP chunk. Inspect only the SSE range and never modify the wire bytes after sending. */
  public static final class Chunk {
    private byte[] wire;
    private int offset;
    private int length;
    private int count = 1;
    private int[] lengths;

    private Chunk() {}
    public byte[] wire() { return wire; }
    public int offset() { return offset; }
    public int length() { return length; }
    public int frameCount() { return count; }
    public int frameLength(int index) {
      if (index < 0 || index >= count) throw new IndexOutOfBoundsException();
      return lengths == null ? length : lengths[index];
    }
  }

  /** Assemble the event directly into its HTTP chunk, without a separate frame-sized array. */
  public Chunk nextChunk() throws IOException {
    Chunk chunk = new Chunk();
    return nextFrame(chunk, false) == null ? null : chunk;
  }

  /** Include up to 32 complete events already buffered, never reading ahead to fill a batch. */
  public Chunk nextBatch() throws IOException {
    Chunk chunk = new Chunk();
    return nextFrame(chunk, true) == null ? null : chunk;
  }

  private byte[] nextFrame(Chunk chunk, boolean batch) throws IOException {
    int cursor = start;
    boolean blank = true;
    ArrayList<byte[]> blocks = null;
    int prefix = 0;
    while (!closed && !eof) {
      while (cursor < end) {
        byte value = buffer[cursor++];
        if (cursor - start > maximum - prefix) throw new IOException("SSE event exceeds the configured limit");
        if (value == '\n') {
          if (blank) {
            if (batch && blocks == null) cursor = bufferedEnd(chunk, cursor);
            return frame(blocks, cursor, chunk);
          }
          blank = true;
        } else if (value != '\r') {
          blank = false;
        }
      }

      // Compact an incomplete frame only when another upstream read is necessary.
      if (start > 0) {
        end -= start;
        System.arraycopy(buffer, start, buffer, 0, end);
        start = 0;
      } else if (end == buffer.length) {
        // Keep full blocks until this event ends, not a growing array for the rest of the connection.
        if (blocks == null) blocks = new ArrayList<>();
        blocks.add(buffer);
        prefix += end;
        buffer = ByteArrayPool.BLOCKS.acquire();
        end = 0;
      }
      cursor = end;
      int count = source.read(buffer, end, buffer.length - end);
      if (count == -1) {
        eof = true;
        byte[] last = closed || (blocks == null && end == 0) ? null : frame(blocks, end, chunk);
        // Only the reading thread can return scratch. close() may race an in-flight read.
        ByteArrayPool.BLOCKS.release(buffer);
        buffer = null;
        return last;
      }
      end += count;
    }
    return null;
  }

  private int bufferedEnd(Chunk chunk, int last) {
    boolean blank = true;
    for (int i = last; i < end && i - last < maximum; i++) {
      if (buffer[i] == '\n') {
        if (blank) {
          if (chunk.lengths == null) {
            chunk.lengths = new int[32];
            chunk.lengths[0] = last - start;
          }
          chunk.lengths[chunk.count++] = i + 1 - last;
          last = i + 1;
          if (chunk.count == chunk.lengths.length) break;
        }
        blank = true;
      } else if (buffer[i] != '\r') {
        blank = false;
      }
    }
    return last;
  }

  private byte[] frame(ArrayList<byte[]> blocks, int cursor, Chunk chunk) {
    int from = start;
    start = cursor;
    if (blocks == null && chunk == null) return Arrays.copyOfRange(buffer, from, cursor);
    int length = (blocks == null ? 0 : blocks.size() * BLOCK_SIZE) + cursor - from;
    byte[] result = chunk == null ? new byte[length] : ChunkEncoder.allocateChunk(length);
    int offset = 0;
    if (chunk != null) {
      chunk.wire = result;
      chunk.length = length;
      chunk.offset = offset = result.length - ChunkEncoder.CRLF.length - length;
    }
    if (blocks != null) for (byte[] block : blocks) {
      System.arraycopy(block, 0, result, offset, BLOCK_SIZE);
      ByteArrayPool.BLOCKS.release(block);
      offset += BLOCK_SIZE;
    }
    System.arraycopy(buffer, from, result, offset, cursor - from);
    return result;
  }

  /** Joins the data fields of one raw frame. No data field returns null; an empty field returns "". */
  public static String data(byte[] frame) {
    return data(frame, (bytes, offset, length) -> new String(bytes, offset, length, StandardCharsets.UTF_8));
  }

  @FunctionalInterface
  public interface DataDecoder<T> {
    T decode(byte[] bytes, int offset, int length);
  }

  /** Decode one read-only UTF-8 range directly from the frame. Only multiline data needs joining. */
  public static <T> T data(byte[] frame, DataDecoder<T> decoder) {
    return data(frame, 0, frame.length, decoder);
  }

  public static <T> T data(byte[] frame, int offset, int size, DataDecoder<T> decoder) {
    if (offset < 0 || size < 0 || offset > frame.length - size) throw new IndexOutOfBoundsException();
    int limit = offset + size;
    int first = -1, length = 0;
    byte[] lines = null;
    for (int start = offset; start < limit;) {
      int end = start;
      while (end < limit && frame[end] != '\n') end++;
      int next = end + 1;
      if (end > start && frame[end - 1] == '\r') end--;
      if (end == start) break;
      if (end - start >= 4 && frame[start] == 'd' && frame[start + 1] == 'a' && frame[start + 2] == 't'
          && frame[start + 3] == 'a' && (end == start + 4 || frame[start + 4] == ':')) {
        int value = Math.min(start + 5, end);
        if (value < end && frame[value] == ' ') value++;
        if (first < 0) {
          first = value;
          length = end - value;
        } else {
          if (lines == null) {
            lines = new byte[size];
            System.arraycopy(frame, first, lines, 0, length);
          }
          lines[length++] = '\n';
          System.arraycopy(frame, value, lines, length, end - value);
          length += end - value;
        }
      }
      start = next;
    }
    if (first < 0) return null;
    return lines == null ? decoder.decode(frame, first, length) : decoder.decode(lines, 0, length);
  }

  @Override
  public void close() throws IOException {
    closed = true;
    source.close();
  }
}
