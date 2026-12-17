package nexus.io.tio.http.common.sse;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

public class SseFrameReaderTest {
  @Test public void batchStopsAtPartialFrameWithoutReadingAheadAndPreservesRanges() throws Exception {
    String first = "data: 中\n\n", second = ": ping\r\n\r\n", tail = "data: tail";
    ByteArrayInputStream source = new ByteArrayInputStream((first + second + tail).getBytes(UTF_8)) {
      @Override public int read(byte[] bytes, int offset, int length) {
        if (available() == 0) throw new AssertionError("Unexpected read ahead");
        return super.read(bytes, offset, length);
      }
    };
    try (SseFrameReader reader = new SseFrameReader(source, 12)) {
      SseFrameReader.Chunk batch = reader.nextBatch();
      assertEquals(2, batch.frameCount());
      assertEquals(first.getBytes(UTF_8).length, batch.frameLength(0));
      assertEquals(second.length(), batch.frameLength(1));
      assertEquals(Integer.toHexString(batch.length()) + "\r\n" + first + second + "\r\n", new String(batch.wire(), UTF_8));
    }
  }

  @Test public void batchLimitsEachFrameAndLeavesOversizeOrIncompleteInputForNextCall() throws Exception {
    String wire = String.join("", java.util.Collections.nCopies(35, "a\n\n")) + "last";
    for (int limit : new int[] { 3, 4 }) {
      try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(wire.getBytes(UTF_8)), limit)) {
        SseFrameReader.Chunk saved = reader.nextBatch();
        assertEquals(32, saved.frameCount());
        assertEquals(96, saved.length());
        assertEquals(3, reader.nextBatch().frameCount());
        if (limit == 3) {
          try { reader.nextBatch(); fail("Expected frame limit"); }
          catch (IOException expected) { assertTrue(expected.getMessage().contains("limit")); }
        } else {
          assertEquals("4\r\nlast\r\n", new String(reader.nextBatch().wire(), UTF_8));
          assertNull(reader.nextBatch());
        }
        assertEquals(wire.substring(0, 96), new String(saved.wire(), saved.offset(), saved.length(), UTF_8));
      }
    }
  }

  @Test public void finalChunkSurvivesReaderReuseAndRepeatedEof() throws Exception {
    byte[] frame = "data: last".getBytes(UTF_8);
    SseFrameReader.Chunk saved;
    try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(frame), frame.length)) {
      saved = reader.nextChunk();
      assertNull(reader.nextFrame());
      assertNull(reader.nextChunk());
    }
    for (int i = 0; i < 70; i++) {
      try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream("data: other".getBytes(UTF_8)), 32)) {
        assertEquals("other", SseFrameReader.data(reader.nextFrame()));
      }
    }
    assertEquals("a\r\ndata: last\r\n", new String(saved.wire(), UTF_8));
  }

  @Test public void decodesSingleDataInPlaceAndJoinsMultilineUtf8() {
    byte[] wire = "event: x\r\ndata: 中🙂\r\nid: 2\r\n\r\n".getBytes(UTF_8);
    String value = SseFrameReader.data(wire, (bytes, start, length) -> {
      assertSame(wire, bytes);
      return new String(bytes, start, length, UTF_8);
    });
    assertEquals("中🙂", value);
    assertNull(SseFrameReader.data(": ping\n\n".getBytes(UTF_8), (b, i, n) -> { throw new AssertionError(); }));
    assertEquals("一\n\n二", SseFrameReader.data("data:一\ndata\ndata: 二".getBytes(UTF_8)));
  }

  @Test public void extractsOnlyDataWithoutChangingWireOrInterpretingProtocolMarkers() {
    String frame = ": ping\r\nevent: test\r\ndata:\r\ndata:  你好🙂\r\nid: 4\r\ndata:last\r\ndata\r\n\r\n";
    byte[] wire = frame.getBytes(UTF_8);
    assertEquals("\n 你好🙂\nlast\n", SseFrameReader.data(wire));
    assertArrayEquals(frame.getBytes(UTF_8), wire);
    assertEquals("", SseFrameReader.data("data\n\n".getBytes(UTF_8)));
    assertEquals("[DONE]", SseFrameReader.data("data: [DONE]".getBytes(UTF_8)));
    assertNull(SseFrameReader.data(": data: x\ndatabase: y\nretry: 10\n\n".getBytes(UTF_8)));
  }

  @Test public void returnsEachBufferedFrameWithoutWaitingForAnotherRead() throws Exception {
    ByteArrayInputStream source = new ByteArrayInputStream(": ping\r\n\r\ndata: one\n\n".getBytes(UTF_8)) {
      @Override public int read() { throw new AssertionError("Expected a bulk read"); }
      @Override public int read(byte[] bytes, int offset, int length) {
        if (available() == 0) throw new AssertionError("Unexpected read after complete frame");
        return super.read(bytes, offset, length);
      }
    };
    try (SseFrameReader reader = new SseFrameReader(source, 11)) {
      assertArrayEquals(": ping\r\n\r\n".getBytes(UTF_8), reader.nextFrame());
      assertArrayEquals("data: one\n\n".getBytes(UTF_8), reader.nextFrame());
    }
  }

  @Test public void handlesSplitCharactersAndDelimitersAndTrailingBytes() throws Exception {
    String first = "event: message\r\ndata: 你好\r\n\r\n";
    byte[] wire = (first + "\ndata: last").getBytes(UTF_8);
    for (int size = 1; size <= wire.length; size++) {
      final int chunk = size;
      ByteArrayInputStream source = new ByteArrayInputStream(wire) {
        @Override public int read(byte[] bytes, int offset, int length) {
          return super.read(bytes, offset, Math.min(chunk, length));
        }
      };
      try (SseFrameReader reader = new SseFrameReader(source, wire.length)) {
        assertArrayEquals(first.getBytes(UTF_8), reader.nextFrame());
        assertArrayEquals(new byte[] { '\n' }, reader.nextFrame());
        assertArrayEquals("data: last".getBytes(UTF_8), reader.nextFrame());
        assertNull(reader.nextFrame());
        assertNull(reader.nextFrame());
      }
    }
  }

  @Test public void chunkOwnsTheExactWireAndExposesOnlyTheEventToDecoders() throws Exception {
    for (int length : new int[] { 15, 16, 255, 256, 8192, 8193, 65536 }) {
      byte[] data = new byte[length - 8];
      Arrays.fill(data, (byte) 'x');
      String frame = "data: " + new String(data, UTF_8) + "\n\n";
      String rest = "data: 一\r\ndata: 二";
      byte[] bytes = (frame + rest).getBytes(UTF_8);
      try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(bytes), Math.max(32, length))) {
        SseFrameReader.Chunk first = reader.nextChunk();
        SseFrameReader.Chunk tail = reader.nextChunk();
        assertNull(reader.nextChunk());
        assertEquals(Integer.toHexString(length) + "\r\n" + frame + "\r\n", new String(first.wire(), UTF_8));
        assertEquals(length, first.length());
        assertArrayEquals(data, SseFrameReader.data(first.wire(), first.offset(), first.length(), (wire, start, size) -> {
          assertSame(first.wire(), wire);
          return Arrays.copyOfRange(wire, start, start + size);
        }));
        assertEquals("一\n二", SseFrameReader.data(tail.wire(), tail.offset(), tail.length(),
            (wire, start, size) -> new String(wire, start, size, UTF_8)));
      }
    }
  }

  @Test public void limitsLargeFramesIncludingDelimiter() throws Exception {
    byte[] wire = new byte[20000];
    Arrays.fill(wire, (byte) 'x');
    wire[wire.length - 2] = wire[wire.length - 1] = '\n';
    try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(wire), wire.length)) {
      assertArrayEquals(wire, reader.nextFrame());
      assertNull(reader.nextFrame());
    }
    try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(wire), wire.length - 1)) {
      try { reader.nextFrame(); fail("Expected frame limit"); }
      catch (IOException expected) { assertTrue(expected.getMessage().contains("limit")); }
    }
  }

  @Test public void handlesFullBlocksWithSplitDelimiterBufferedNextFrameAndExactEof() throws Exception {
    byte[] large = new byte[8192 * 3 + 1];
    Arrays.fill(large, (byte) 'x');
    large[large.length - 2] = large[large.length - 1] = '\n';
    byte[] small = "data: ok\n\n".getBytes(UTF_8);
    byte[] tail = new byte[8192 * 2];
    Arrays.fill(tail, (byte) 'y');
    java.io.ByteArrayOutputStream wire = new java.io.ByteArrayOutputStream();
    wire.write(small);
    wire.write(large);
    wire.write(small);
    wire.write(tail);
    try (SseFrameReader reader = new SseFrameReader(new ByteArrayInputStream(wire.toByteArray()), large.length)) {
      assertArrayEquals(small, reader.nextFrame());
      byte[] received = reader.nextFrame();
      assertArrayEquals(small, reader.nextFrame());
      assertArrayEquals(tail, reader.nextFrame());
      assertNull(reader.nextFrame());
      assertArrayEquals(large, received);
    }
  }
}
