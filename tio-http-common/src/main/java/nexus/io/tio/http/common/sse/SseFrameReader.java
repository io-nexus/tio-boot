package nexus.io.tio.http.common.sse;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

/** Reads raw SSE frames without decoding fields, comments or UTF-8. */
public final class SseFrameReader implements Closeable {
  private static final int BLOCK_SIZE = 8192;
  private final InputStream source;
  private final int maximum;
  private byte[] buffer = new byte[BLOCK_SIZE];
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
    int cursor = start;
    boolean blank = true;
    ArrayList<byte[]> blocks = null;
    int prefix = 0;
    while (!closed && !eof) {
      while (cursor < end) {
        byte value = buffer[cursor++];
        if (cursor - start > maximum - prefix) throw new IOException("SSE event exceeds the configured limit");
        if (value == '\n') {
          if (blank) return frame(blocks, cursor);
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
        buffer = new byte[BLOCK_SIZE];
        end = 0;
      }
      cursor = end;
      int count = source.read(buffer, end, buffer.length - end);
      if (count == -1) {
        eof = true;
        return closed || (blocks == null && end == 0) ? null : frame(blocks, end);
      }
      end += count;
    }
    return null;
  }

  private byte[] frame(ArrayList<byte[]> blocks, int cursor) {
    int from = start;
    start = cursor;
    if (blocks == null) return Arrays.copyOfRange(buffer, from, cursor);
    byte[] result = new byte[blocks.size() * BLOCK_SIZE + cursor - from];
    int offset = 0;
    for (byte[] block : blocks) {
      System.arraycopy(block, 0, result, offset, BLOCK_SIZE);
      offset += BLOCK_SIZE;
    }
    System.arraycopy(buffer, from, result, offset, cursor - from);
    return result;
  }

  /** Joins the data fields of one raw frame. No data field returns null; an empty field returns "". */
  public static String data(byte[] frame) {
    String first = null;
    StringBuilder lines = null;
    for (int start = 0; start < frame.length;) {
      int end = start;
      while (end < frame.length && frame[end] != '\n') end++;
      int next = end + 1;
      if (end > start && frame[end - 1] == '\r') end--;
      if (end == start) break;
      if (end - start >= 4 && frame[start] == 'd' && frame[start + 1] == 'a' && frame[start + 2] == 't'
          && frame[start + 3] == 'a' && (end == start + 4 || frame[start + 4] == ':')) {
        int value = Math.min(start + 5, end);
        if (value < end && frame[value] == ' ') value++;
        String part = new String(frame, value, end - value, StandardCharsets.UTF_8);
        if (first == null) {
          first = part;
        } else {
          if (lines == null) lines = new StringBuilder(first);
          lines.append('\n').append(part);
        }
      }
      start = next;
    }
    return lines == null ? first : lines.toString();
  }

  @Override
  public void close() throws IOException {
    closed = true;
    source.close();
  }
}
