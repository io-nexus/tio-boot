package nexus.io.tio.utils.hutool;

import static org.junit.Assert.*;
import org.testng.annotations.Test;

public class BufferAppendBoundaryTest {
  @Test
  public void prefixWritesStopInsideSharedSegmentsAndRejectUnwrittenBytes() throws Exception {
    FastByteArrayOutputStream stream = new FastByteArrayOutputStream(8);
    stream.write(1);
    stream.writeShared(new byte[]{2, 3, 4});
    stream.write(5);
    byte[] expected = {1, 2, 3, 4, 5};
    for (int n = 0; n <= expected.length; n++) {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      stream.writeTo(out, n);
      assertArrayEquals(java.util.Arrays.copyOf(expected, n), out.toByteArray());
    }
    for (int n : new int[]{-1, 6}) {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      try {
        stream.writeTo(out, n);
        fail("Invalid prefix length");
      } catch (IndexOutOfBoundsException expectedError) {
        assertEquals(0, out.size());
      }
    }
  }

  @Test
  public void sharedSegmentsSealOnlyTheTailAndSurviveFurtherWrites() throws Exception {
    FastByteBuffer buffer = new FastByteBuffer(8);
    byte[] payload = {2, 3, 4};
    buffer.append((byte) 1);
    buffer.appendShared(new byte[0]);
    assertEquals(0, buffer.index());
    buffer.appendShared(payload);
    assertSame(payload, buffer.array(1));
    buffer.appendShared(payload);
    buffer.append((byte) 5);
    assertArrayEquals(new byte[]{1, 2, 3, 4, 2, 3, 4, 5}, buffer.toArray());
    assertArrayEquals(new byte[]{4, 2, 3}, buffer.toArray(3, 3));
    buffer.reset();
    assertNull(buffer.array(1));
    assertNull(buffer.array(2));

    FastByteArrayOutputStream shared = new FastByteArrayOutputStream();
    FastByteArrayOutputStream copied = new FastByteArrayOutputStream();
    for (int i = 0; i < 20; i++) {
      shared.writeShared(payload);
      shared.write(i);
      copied.write(payload);
      copied.write(i);
    }
    assertTrue(copied.contentEquals(shared));
    assertArrayEquals(new byte[]{2, 3, 4}, payload);
    shared.reset();
    assertEquals(0, shared.size());
  }

  @Test
  public void comparesOnlyWrittenBytesAcrossDifferentChunkBoundaries() throws Exception {
    FastByteArrayOutputStream a = new FastByteArrayOutputStream(3);
    FastByteArrayOutputStream b = new FastByteArrayOutputStream(5);
    assertTrue(a.contentEquals(b));
    assertFalse(a.contentEquals(null));
    byte[] bytes = "test中文🙂\0".getBytes("UTF-8");
    for (byte value : bytes) a.write(value);
    b.write(bytes, 0, 5);
    b.write(bytes, 5, bytes.length - 5);
    assertTrue(a.contentEquals(b));
    assertTrue(b.contentEquals(a));
    b.write(0);
    assertFalse(a.contentEquals(b));
    b.reset();
    b.write(bytes, 0, bytes.length - 1);
    b.write(42);
    assertFalse(a.contentEquals(b));
    b.reset();
    b.write(bytes, 0, 4);
    assertEquals("test", b.toString("UTF-8"));
    assertArrayEquals(bytes, a.toByteArray());
  }

  private static class BoundedBuffer extends FastByteBuffer {
    private int appends;
    BoundedBuffer() {
      super(2);
    }
    @Override
    public FastByteBuffer append(byte[] bytes, int offset, int length) {
      // Bound the old self-append loop without allocating unbounded memory.
      if (++appends > 20) {
        throw new AssertionError("Self-append did not terminate");
      }
      return super.append(bytes, offset, length);
    }
  }

  @Test
  public void selfAppendAcrossChunksDuplicatesOriginalOnce() {
    BoundedBuffer buffer = new BoundedBuffer();
    for (int i = 1; i <= 5; i++) {
      buffer.append((byte) i);
    }
    assertSame(buffer, buffer.append(buffer));
    assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 1, 2, 3, 4, 5}, buffer.toArray());
  }

  @Test
  public void selfAppendWithinOneChunkAndEmptyBufferWorks() {
    FastByteBuffer buffer = new FastByteBuffer(16);
    buffer.append(buffer);
    assertEquals(0, buffer.size());
    buffer.append(new byte[] {1, 2, 3});
    buffer.append(buffer);
    assertArrayEquals(new byte[] {1, 2, 3, 1, 2, 3}, buffer.toArray());
  }

  @Test
  public void overflowedSourceRangeDoesNotAllocateOrChangeState() {
    FastByteBuffer buffer = new FastByteBuffer(2);
    try {
      buffer.append(new byte[1], Integer.MAX_VALUE, 1);
      fail("Invalid source range must be rejected");
    } catch (IndexOutOfBoundsException expected) {
      assertEquals(-1, buffer.index());
      assertEquals(0, buffer.size());
      assertEquals(0, buffer.offset());
    }
    buffer.append((byte) 7);
    assertArrayEquals(new byte[] {7}, buffer.toArray());
  }

  @Test
  public void resetReleasesAllPreviouslyUsedChunks() {
    FastByteBuffer buffer = new FastByteBuffer(2);
    for (int i = 0; i < 7; i++) {
      buffer.append((byte) i);
    }
    int last = buffer.index();
    buffer.reset();
    assertEquals(-1, buffer.index());
    assertEquals(0, buffer.size());
    for (int i = 0; i <= last; i++) {
      assertNull(buffer.array(i));
    }
    buffer.append((byte) 9);
    assertArrayEquals(new byte[] {9}, buffer.toArray());
  }

  @Test
  public void appendingAnotherBufferPreservesSourceAndOrder() {
    FastByteBuffer source = new FastByteBuffer(2);
    for (int i = 1; i <= 5; i++) {
      source.append((byte) i);
    }
    FastByteBuffer target = new FastByteBuffer(3);
    target.append((byte) 0);
    target.append(source);
    assertArrayEquals(new byte[] {0, 1, 2, 3, 4, 5}, target.toArray());
    assertArrayEquals(new byte[] {1, 2, 3, 4, 5}, source.toArray());
  }
}
