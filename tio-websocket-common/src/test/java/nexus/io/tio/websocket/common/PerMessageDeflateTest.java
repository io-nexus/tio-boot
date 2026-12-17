package nexus.io.tio.websocket.common;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;
import org.junit.Test;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.server.ServerChannelContext;
import nexus.io.tio.server.ServerTioConfig;

public class PerMessageDeflateTest {
  @Test public void clientReadsLastContinuationIntoTheReturnedArrayAfterPing() throws Exception {
    byte[] wire = {1, 1, 'a', (byte) 137, 0, (byte) 128, 3, 'b', 'c', 'd'};
    byte[][] target = new byte[1][];
    DataInputStream input = new DataInputStream(new ByteArrayInputStream(wire) {
      @Override public int read(byte[] bytes, int offset, int length) {
        if (pos >= 7) target[0] = bytes;
        return super.read(bytes, offset, Math.min(2, length));
      }
    });
    WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
    assertEquals(Opcode.PING, reader.read(input, 4, null).getWsOpcode());
    WebSocketPacket message = reader.read(input, 4, null);
    assertSame(target[0], message.getBody());
    assertEquals(Opcode.TEXT, message.getWsOpcode());
    assertEquals(4, message.getWsBodyLength());
    assertArrayEquals(new byte[]{'a', 'b', 'c', 'd'}, message.getBody());
    DataInputStream over = new DataInputStream(new ByteArrayInputStream(wire));
    assertEquals(Opcode.PING, reader.read(over, 3, null).getWsOpcode());
    assertThrows(WebSocketServerDecoder.MessageTooLargeException.class, () -> reader.read(over, 3, null));
    assertEquals(3, over.available());
  }

  @Test public void fragmentedTextIsIndependentOfEarlierPacketsAndKeepsTheNextFrame() throws Exception {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("fragments"));
    byte[] tail = new byte[65537];
    Arrays.fill(tail, (byte) 'z');
    int max = 1 + tail.length;
    ByteBuffer wire = ByteBuffer.allocate(3 + 2 + 10 + tail.length + 2);
    wire.put((byte) 1).put((byte) 1).put((byte) 'a');
    wire.put((byte) 0).put((byte) 0);
    wire.put((byte) 128).put((byte) 127).putLong(tail.length).put(tail);
    wire.put((byte) 137).put((byte) 0).flip();
    WebSocketMessageDecoder.decode(wire, context, max, new WebSocketPacket()).getBody()[0] = 'x';
    WebSocketMessageDecoder.decode(wire, context, max, new WebSocketPacket());
    WebSocketPacket packet = WebSocketMessageDecoder.decode(wire, context, max, new WebSocketPacket());
    assertEquals(Opcode.TEXT, packet.getWsOpcode());
    assertEquals(max, packet.getWsBodyLength());
    assertEquals('a', packet.getBody()[0]);
    assertArrayEquals(tail, Arrays.copyOfRange(packet.getBody(), 1, max));
    assertEquals(Opcode.PING, WebSocketMessageDecoder.decode(wire, context, max, new WebSocketPacket()).getWsOpcode());
  }

  @Test public void clientUsesScratchForShortCompressedMessagesWithoutPublishingIt() throws Exception {
    WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(PerMessageDeflate.PARAMETERS)) {
      byte[] previous = null;
      for (int size : new int[]{512, 1500, 1048576 + 8193, 190}) {
        byte[] body = new byte[size];
        if (size == 1500) new Random(27).nextBytes(body);
        Arrays.fill(body, size == 1500 ? 700 : 0, size, (byte) 'z');
        byte[] data = compressed(body);
        int header = data.length < 126 ? 2 : 4;
        ByteBuffer wire = ByteBuffer.allocate(header + data.length + 2);
        WebSocketEncoder.header(wire, Opcode.TEXT, 0xc0, data.length, false);
        wire.put(data).put((byte) 0x89).put((byte) 0);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(wire.array()) {
          @Override public int read(byte[] bytes, int offset, int length) {
            if (pos >= header && pos < header + data.length) assertEquals(data.length <= 512 ? 512 : 8192, bytes.length);
            return super.read(bytes, offset, Math.min(7, length));
          }
        });
        byte[] result = reader.read(input, size * 2, decoder).getBody();
        assertArrayEquals(body, result);
        assertEquals(Opcode.PING, reader.read(input, size * 2, decoder).getWsOpcode());
        if (previous == null) previous = result;
        assertEquals('z', previous[0]);
        assertThrows(EOFException.class, () -> reader.read(new DataInputStream(
            new ByteArrayInputStream(wire.array(), 0, header + data.length - 1)), size * 2, decoder));
      }
    }
  }

  @Test public void clientReadsCompressedInputInBoundedBlocksAndLeavesTheNextFrame() throws Exception {
    byte[] body = new byte[130000];
    new Random(127).nextBytes(body);
    Arrays.fill(body, 72000, body.length, (byte) 1);
    WebSocketPacket packet = new WebSocketPacket();
    packet.setBody(body);
    byte[] first = WebSocketEncoder.encode(packet, false, true, ByteBuffer::allocate).array();
    assertEquals(0xc2, first[0] & 255);
    byte[] wire = Arrays.copyOf(first, first.length + 2);
    wire[first.length] = (byte) 0x89;
    DataInputStream input = new DataInputStream(new ByteArrayInputStream(wire) {
      private byte[] block;
      @Override public int read(byte[] bytes, int start, int length) {
        assertTrue("read requested " + length, length <= 8192);
        if (bytes.length > 10) {
          if (block == null) block = bytes;
          assertSame("Only one wire buffer per message", block, bytes);
        }
        return super.read(bytes, start, Math.min(997, length));
      }
    });
    WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(PerMessageDeflate.PARAMETERS)) {
      byte[] result = reader.read(input, body.length, decoder).getBody();
      assertEquals(Opcode.PING, reader.read(input, body.length, decoder).getWsOpcode());
      assertThrows(EOFException.class, () -> reader.read(new DataInputStream(
          new ByteArrayInputStream(first, 0, first.length - 1)), body.length, decoder));
      assertThrows(WebSocketServerDecoder.MessageTooLargeException.class, () -> reader.read(
          new DataInputStream(new ByteArrayInputStream(first)), body.length - 1, decoder));
      assertArrayEquals(body, reader.read(new DataInputStream(new ByteArrayInputStream(first)), body.length, decoder).getBody());
      assertArrayEquals(body, result);
    }
  }

  @Test public void pullClientExpandsLargeIndependentMessagesWithoutConsumingTheFollowingFrame() throws Exception {
    byte[] body = new byte[3 * 1048576 + 7];
    Arrays.fill(body, (byte) 'z');
    WebSocketPacket packet = new WebSocketPacket();
    packet.setBody(body);
    byte[] frame = WebSocketEncoder.encode(packet, false, true, ByteBuffer::allocate).array();
    assertEquals(0xc2, frame[0] & 255);
    assertTrue(frame.length > 8192);
    byte[] wire = Arrays.copyOf(frame, frame.length + 2);
    wire[frame.length] = (byte) 0x89;
    DataInputStream input = new DataInputStream(new ByteArrayInputStream(wire) {
      @Override public int read(byte[] bytes, int offset, int length) {
        assertTrue(length <= 8192);
        return super.read(bytes, offset, Math.min(37, length));
      }
    });
    WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(PerMessageDeflate.PARAMETERS)) {
      byte[] result = reader.read(input, body.length, decoder).getBody();
      assertEquals(Opcode.PING, reader.read(input, body.length, decoder).getWsOpcode());
      assertThrows(EOFException.class, () -> reader.read(new DataInputStream(
          new ByteArrayInputStream(frame, 0, frame.length - 1)), body.length, decoder));
      assertThrows(WebSocketServerDecoder.MessageTooLargeException.class, () -> reader.read(
          new DataInputStream(new ByteArrayInputStream(frame)), body.length - 1, decoder));
      assertArrayEquals(body, reader.read(new DataInputStream(new ByteArrayInputStream(frame)), body.length, decoder).getBody());
      assertArrayEquals(body, result);
    }
  }

  @Test public void largeStreamPreservesTheDictionaryAcrossMessages() throws Exception {
    byte[] body = new byte[3 * 1048576];
    byte[] tail = new byte[8192];
    new Random(127).nextBytes(tail);
    System.arraycopy(tail, 0, body, body.length - tail.length, tail.length);
    Deflater encoder = new Deflater(Deflater.BEST_SPEED, true);
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder("permessage-deflate")) {
      byte[] buffer = new byte[65536];
      encoder.setInput(body);
      int length = encoder.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH) - 4;
      assertTrue(length > 8192 && length < buffer.length - 4);
      assertArrayEquals(body, decoder.decode(new DataInputStream(new ByteArrayInputStream(buffer)), length, body.length));
      encoder.setInput(tail);
      int next = encoder.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH) - 4;
      assertTrue(next > 0 && next < 512);
      assertArrayEquals(tail, decoder.decode(Arrays.copyOf(buffer, next), tail.length));
    } finally { encoder.end(); }
  }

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

  @Test public void serverConsumesCompressedBlocksOnSuccessAndOverflow() throws Exception {
    checkServerBlocks(131073);
    checkServerBlocks(1048576 + 8193);
  }

  private static void checkServerBlocks(int size) throws Exception {
    byte[] original = new byte[size];
    Arrays.fill(original, (byte) 'x');
    byte[] wire = compressed(original);
    for (int limit : new int[]{original.length, original.length - 1}) {
      ArrayList<byte[]> blocks = new ArrayList<>();
      for (int i = 0; i < wire.length; i += 37) {
        blocks.add(Arrays.copyOfRange(wire, i, Math.min(i + 37, wire.length)));
      }
      if (limit == original.length) assertArrayEquals(original, PerMessageDeflate.decompress(blocks, limit));
      else assertThrows(WebSocketServerDecoder.MessageTooLargeException.class, () -> PerMessageDeflate.decompress(blocks, limit));
      assertTrue("The decoder owns the compressed input blocks", blocks.isEmpty());
    }
    ArrayList<byte[]> broken = new ArrayList<>();
    broken.add(wire);
    broken.add(new byte[]{-1, -1, -1, -1, -1});
    assertThrows(TioDecodeException.class, () -> PerMessageDeflate.decompress(broken, original.length));
    assertTrue(broken.isEmpty());
  }

  @Test public void serverReplaysABurstInTheTailButNotAnOrdinarySequenceOfBlocks() throws Exception {
    byte[] prefix = new byte[1200000];
    new Random(47).nextBytes(prefix);
    for (boolean burst : new boolean[]{false, true}) {
      byte[] body = Arrays.copyOf(prefix, 5 * 1048576);
      if (!burst) {
        new Random(31).nextBytes(body);
        for (int i = 0; i < body.length; i++) body[i] &= 3;
      }
      WebSocketPacket packet = new WebSocketPacket();
      packet.setBody(body);
      byte[] wire = WebSocketEncoder.encode(packet, false, true, ByteBuffer::allocate).array();
      assertEquals(0xc2, wire[0] & 255);
      assertTrue(wire.length > 1048576 && wire.length * 8 < 32 * 1048576);
      int[] replays = {0};
      ArrayList<byte[]> blocks = new ArrayList<byte[]>() {
        @Override public byte[] set(int index, byte[] value) {
          if (index == 0 && value == null) replays[0]++;
          return super.set(index, value);
        }
      };
      for (int i = 10; i < wire.length; i += 65536) {
        blocks.add(Arrays.copyOfRange(wire, i, Math.min(wire.length, i + 65536)));
      }
      assertArrayEquals(body, PerMessageDeflate.decompress(blocks, 32 * 1048576));
      assertEquals(burst ? 1 : 0, replays[0]);
      assertTrue(blocks.isEmpty());
    }
  }

  @Test public void highExpansionPreservesTheExactLimitAndIndependentClientState() throws Exception {
    byte[] original = new byte[1048576 + 8193];
    Arrays.fill(original, (byte) 'z');
    byte[] wire = compressed(original);
    assertArrayEquals(original, PerMessageDeflate.decompress(wire, original.length));
    assertThrows(WebSocketServerDecoder.MessageTooLargeException.class,
        () -> PerMessageDeflate.decompress(wire, original.length - 1));
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(PerMessageDeflate.PARAMETERS)) {
      byte[] result = decoder.decode(wire, original.length * 2);
      byte[] next = new byte[8192];
      assertArrayEquals(next, decoder.decode(compressed(next), next.length));
      assertArrayEquals(original, result);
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
