package nexus.io.tio.core.pool;

import static org.junit.Assert.*;
import org.junit.Test;

public class ByteArrayPoolTest {
  @Test public void clearsRetainedBytesAndBoundsIdleStorage() {
    ByteArrayPool pool = new ByteArrayPool(64, 1);
    byte[] first = pool.acquire(), second = pool.acquire();
    first[63] = 42;
    pool.release(new byte[65]);
    pool.release(first);
    pool.release(second);
    byte[] recycled = pool.acquire();
    assertSame(first, recycled);
    assertArrayEquals(new byte[64], recycled);
    assertNotSame(second, pool.acquire());
  }
}
