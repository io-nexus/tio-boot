package nexus.io.tio.http.common.sse;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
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
    while (!closed && !eof) {
      while (cursor < end) {
        byte value = buffer[cursor++];
        if (cursor - start > maximum) throw new IOException("SSE event exceeds the configured limit");
        if (value == '\n') {
          if (blank) {
            byte[] frame = Arrays.copyOfRange(buffer, start, cursor);
            start = cursor;
            return frame;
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
        buffer = Arrays.copyOf(buffer, (int) Math.min(2L * end, (long) maximum + 1));
      }
      cursor = end;
      int count = source.read(buffer, end, Math.min(BLOCK_SIZE, buffer.length - end));
      if (count == -1) {
        eof = true;
        return closed || end == 0 ? null : Arrays.copyOf(buffer, end);
      }
      end += count;
    }
    return null;
  }

  @Override
  public void close() throws IOException {
    closed = true;
    source.close();
  }
}
