package nexus.io.tio.http.server.util;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import org.junit.Test;
import nexus.io.http.common.sse.ChunkedPacket;
import nexus.io.tio.core.pool.EncodedBuffer;

public class SseEmitterTest {
  @Test public void sendsPrivateWireBytesWithoutCopyingThemAgain() {
    byte[] data = "中🙂".getBytes(UTF_8);
    ChunkedPacket packet = SseEmitter.chunkPacket(data);
    data[0] = 0;
    try (EncodedBuffer send = EncodedBuffer.borrowed(packet.getPreEncodedByteBuffer())) {
      assertSame(packet.getBytes(), send.buffer().array());
      assertEquals('7', send.buffer().get());
    }
    assertEquals(0, packet.getPreEncodedByteBuffer().position());
    assertEquals("7\r\n中🙂\r\n", new String(packet.getBytes(), UTF_8));
    assertEquals("0\r\n\r\n", new String(SseEmitter.chunkPacket(new byte[0]).getBytes(), UTF_8));
  }
}
