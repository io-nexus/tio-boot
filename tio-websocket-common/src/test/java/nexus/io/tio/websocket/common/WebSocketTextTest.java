package nexus.io.tio.websocket.common;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import nexus.io.tio.server.ServerChannelContext;
import nexus.io.tio.server.ServerTioConfig;

public class WebSocketTextTest {
  private final ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("text"));

  private void check(String text, boolean negotiate, boolean compressed) throws Exception {
    WebSocketSessionContext session = new WebSocketSessionContext();
    session.setPerMessageDeflate(negotiate);
    context.set(session);
    byte[] expected = text.getBytes(StandardCharsets.UTF_8);
    WebSocketText message = new WebSocketText(text);
    assertEquals(expected.length, message.byteLength());
    ByteArrayOutputStream sink = new ByteArrayOutputStream() {
      @Override public void write(byte[] bytes, int start, int length) {
        assertTrue(bytes.length <= 16384);
        super.write(bytes, start, length);
      }
    };
    message.writeClientFrame(sink, negotiate);
    ByteBuffer frame = ByteBuffer.wrap(sink.toByteArray());
    assertEquals(compressed ? 0xc1 : 0x81, frame.get(0) & 255);
    assertTrue((frame.get(1) & 128) != 0);
    assertArrayEquals(expected, WebSocketMessageDecoder.decode(frame, context, expected.length, new WebSocketPacket()).getBody());
    assertFalse(frame.hasRemaining());
  }

  @Test public void byteLengthAndMaskSpanUnicodeAndHeaderBoundaries() throws Exception {
    for (int size : new int[]{0, 125, 126, 65535, 65536, 1048576}) {
      char[] value = new char[size];
      Arrays.fill(value, 'a');
      check(new String(value), false, false);
    }
    char[] all = new char[65536];
    for (int i = 0; i < all.length; i++) all[i] = (char) i;
    check(new String(all) + "中\ud83d\ude80\ud800", false, false);
  }

  @Test public void compressedBlocksRoundTripAndShortMessagesStayPlain() throws Exception {
    check("hello", true, false);
    char[] data = new char[1048576];
    Random random = new Random(17);
    for (int i = 0; i < data.length; i++) data[i] = (char) ('a' + random.nextInt(26));
    check(new String(data) + "\ud83d\ude80\udc00", true, true);
  }

  @Test public void segmentsStayInOneFrameAndKeepTheirOriginalByteBudget() throws Exception {
    WebSocketSessionContext session = new WebSocketSessionContext();
    session.setPerMessageDeflate(true);
    context.set(session);
    String large = new String(new char[16384 * 16]).replace('\0', 'x');
    for (String[] parts : new String[][]{{"[\"", large, "中文😀", large, "\"]"}, {large, ""},
        {"\ud83d", "", "\ude80", large}, {"", "hello"}, {},
        {large + "\ud83d", "", "", "\ude80\ud83d", "\ude80中\ud83d", "\ude80" + large},
        {"\ud800", "\ud83d", "\ude80", "\udc00", "\ud800", ""}}) {
      byte[] expected = String.join("", parts).getBytes(StandardCharsets.UTF_8);
      WebSocketText text = WebSocketText.ofParts(parts);
      Arrays.fill(parts, "mutated");
      assertEquals(expected.length, text.byteLength());
      for (boolean compression : new boolean[]{true, false}) {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        text.writeClientFrame(sink, compression);
        ByteBuffer wire = ByteBuffer.wrap(sink.toByteArray());
        assertEquals(compression && expected.length >= 1024 ? 0xc1 : 0x81, wire.get(0) & 255);
        assertArrayEquals(expected, WebSocketMessageDecoder.decode(wire, context, expected.length, new WebSocketPacket()).getBody());
        assertFalse(wire.hasRemaining());
      }
    }
  }

  @Test public void writeFailurePropagatesWithoutMutatingTheMessage() throws Exception {
    char[] data = new char[262144];
    Arrays.fill(data, 'x');
    WebSocketText message = new WebSocketText(new String(data));
    OutputStream broken = new OutputStream() {
      @Override public void write(int value) throws IOException { throw new IOException("closed"); }
    };
    assertThrows(IOException.class, () -> message.writeClientFrame(broken, true));
    ByteArrayOutputStream sink = new ByteArrayOutputStream();
    message.writeClientFrame(sink, false);
    assertEquals(message.byteLength() + 14, sink.size());
  }
}
