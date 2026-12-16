package nexus.io.tio.core.pool;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;

/** Bounded scratch space shared across connections, never attached to a thread. */
public final class ByteArrayPool {
  public static final ByteArrayPool BLOCKS = new ByteArrayPool(8192, 64);
  private final int size;
  private final ArrayBlockingQueue<byte[]> free;

  public ByteArrayPool(int size, int capacity) {
    if (size <= 0) throw new IllegalArgumentException("Invalid block size");
    this.size = size;
    free = new ArrayBlockingQueue<>(capacity);
  }

  public int size() { return size; }

  public byte[] acquire() {
    byte[] block = free.poll();
    return block == null ? new byte[size] : block;
  }

  /** Relinquish exclusive ownership exactly once. Never recycle published payloads. */
  public void release(byte[] block) {
    if (block.length != size || free.remainingCapacity() == 0) return;
    Arrays.fill(block, (byte) 0);
    free.offer(block);
  }
}
