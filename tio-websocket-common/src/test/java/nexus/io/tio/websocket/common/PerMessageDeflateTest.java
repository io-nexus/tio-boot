package nexus.io.tio.websocket.common;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.server.ServerChannelContext;
import nexus.io.tio.server.ServerTioConfig;

public class PerMessageDeflateTest {
  @Test public void multiChunkFramesAndPlainFallbackRoundTripOnBothEndpoints() throws Exception {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("deflate"));
    WebSocketSessionContext session = new WebSocketSessionContext();
    session.setPerMessageDeflate(true);
    context.set(session);
    byte[] body = new byte[196609];
    new Random(123).nextBytes(body);
    for (boolean compressible : new boolean[]{false, true}) {
      if (compressible) Arrays.fill(body, 80001, body.length, (byte) 0);
      WebSocketPacket packet = new WebSocketPacket();
      packet.setBodys(new byte[][]{Arrays.copyOf(body, 70003), Arrays.copyOfRange(body, 70003, body.length), new byte[0]});
      packet.setWsEof(true);
      for (boolean masked : new boolean[]{true, false}) {
        ByteBuffer frame = WebSocketEncoder.encode(packet, masked, context, ByteBuffer::allocate);
        frame.flip();
        assertEquals(compressible ? 0xc2 : 0x82, frame.get(0) & 255);
        assertEquals(masked ? 0xff : 0x7f, frame.get(1) & 255);
        assertArrayEquals(body, WebSocketMessageDecoder.decode(frame, context, body.length, new WebSocketPacket()).getBody());
        assertFalse(frame.hasRemaining());
      }
    }
  }

  @Test public void exactLimitAllowsFlushButRejectsAnExtraByte() throws Exception {
    for (int size : new int[]{511, 512, 513, 8191, 8192, 8193, 65536}) {
      byte[] body = new byte[size];
      byte[] wire = compressed(body);
      assertArrayEquals(body, PerMessageDeflate.decompress(wire, size));
      assertThrows(WebSocketServerDecoder.MessageTooLargeException.class, () -> PerMessageDeflate.decompress(wire, size - 1));
    }
    assertThrows(TioDecodeException.class, () -> PerMessageDeflate.decompress(new byte[]{-1}, 8192));
  }

  @Test public void exactBlockResultRemainsOwnedByCallerAcrossOtherMessages() throws Exception {
    byte[] original = new byte[8192];
    Arrays.fill(original, (byte) 37);
    byte[] first = PerMessageDeflate.decompress(compressed(original), original.length);
    for (int size : new int[]{512, 8191, 8192, 8193, 8192 * 80}) {
      byte[] next = new byte[size];
      Arrays.fill(next, (byte) 65);
      assertArrayEquals(next, PerMessageDeflate.decompress(compressed(next), size));
      assertArrayEquals(original, first);
    }
  }

  private static byte[] compressed(byte[] body) {
    try (PerMessageDeflate.Chunks out = new PerMessageDeflate.Chunks()) {
      assertTrue(PerMessageDeflate.compress(new byte[][]{body}, body.length, out));
      assertEquals(1, out.parts.size());
      assertTrue(out.parts.get(0).length <= 8192);
      return Arrays.copyOf(out.parts.get(0), out.size);
    }
  }
}
