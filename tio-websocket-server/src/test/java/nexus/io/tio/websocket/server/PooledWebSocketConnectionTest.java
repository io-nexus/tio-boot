package nexus.io.tio.websocket.server;

import static org.junit.Assert.*;
import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.Test;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.pool.EncodedBuffer;
import nexus.io.tio.http.common.*;
import nexus.io.tio.server.*;
import nexus.io.tio.websocket.common.*;
import nexus.io.tio.websocket.server.handler.IWebSocketHandler;

public class PooledWebSocketConnectionTest {
  @Test public void handshakeAndMultipleFramesReuseOneConnection() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      for (int size : new int[]{5, 126, 65536, 7, 524288}) {
        byte[] body = new byte[size]; new Random(size).nextBytes(body);
        send(output, Opcode.BINARY, true, body);
        assertArrayEquals(body, receive(input, Opcode.BINARY));
      }
    });
  }

  @Test public void pingBetweenFragmentsPreservesPayloadAndMessage() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      send(output, Opcode.TEXT, false, new byte[]{'a'});
      send(output, Opcode.PING, true, new byte[]{0, -1});
      send(output, Opcode.NOT_FIN, true, new byte[]{'b'});
      assertArrayEquals(new byte[]{0, -1}, receive(input, Opcode.PONG));
      assertArrayEquals(new byte[]{'a', 'b'}, receive(input, Opcode.TEXT));
      send(output, Opcode.PING, true, new byte[0]);
      assertEquals(0, receive(input, Opcode.PONG).length);
    });
  }

  @Test public void rejectsOversizedFrameFromHeader() throws Exception {
    assertTooLarge(524289);
  }

  @Test public void validatesPerServerLimitAndAllowsLargerFrames() throws Exception {
    WebsocketServerConfig ws = new WebsocketServerConfig(0, false);
    assertEquals(524288, ws.getMaxMessageSize());
    for (int invalid : new int[]{-1, 0, Integer.MAX_VALUE - 13, Integer.MAX_VALUE}) {
      assertThrows(IllegalArgumentException.class, () -> ws.setMaxMessageSize(invalid));
    }
    ws.setMaxMessageSize(1048576);
    exchange(ws, (input, output) -> {
      byte[] body = new byte[1048576];
      send(output, Opcode.BINARY, true, body);
      assertArrayEquals(body, receive(input, Opcode.BINARY));
      send(output, Opcode.BINARY, false, body);
      send(output, Opcode.NOT_FIN, true, new byte[0]);
      assertArrayEquals(body, receive(input, Opcode.BINARY));
    });
  }

  @Test public void waitsForEntireMaskedFrameAtNonzeroPosition() throws Exception {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("frame-wait"));
    ByteBuffer partial = ByteBuffer.allocate(20).putInt(1).putShort((short) 0x82ff).putLong(200000);
    partial.position(4);
    assertNull(WebSocketServerDecoder.decode(partial, context));
    assertEquals(Integer.valueOf(200014), context.packetNeededLength);
  }

  @Test public void doesNotTruncateLongLength() throws Exception {
    assertTooLarge((1L << 32) + 1);
    assertTooLarge(Long.MIN_VALUE);
  }

  private void assertTooLarge(long length) throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      output.write(ByteBuffer.allocate(15).putShort((short) 0x82ff).putLong(length).array());
      assertClose(input);
    });
  }

  @Test public void limitsTotalFragmentPayload() throws Exception {
    exchange(new WebsocketServerConfig(0, false), (input, output) -> {
      send(output, Opcode.BINARY, false, new byte[524288]);
      send(output, Opcode.NOT_FIN, true, new byte[]{1});
      assertClose(input);
    });
  }

  private static void assertClose(DataInputStream input) throws IOException {
    byte[] close = receive(input, Opcode.CLOSE);
    assertEquals(1009, ByteBuffer.wrap(close).getShort());
    assertTrue(close.length > 2);
    assertEquals(-1, input.read());
  }

  private static void send(OutputStream output, Opcode opcode, boolean fin, byte[] body) throws IOException {
    WebSocketPacket packet = new WebSocketPacket(body);
    packet.setWsOpcode(opcode); packet.setWsEof(fin);
    try (EncodedBuffer encoded = WebSocketClientEncoder.encodeBuffer(packet, null, null)) {
      ByteBuffer bytes = encoded.buffer(); byte[] wire = new byte[bytes.remaining()]; bytes.get(wire); output.write(wire); output.flush();
    }
  }

  private static byte[] receive(DataInputStream input, Opcode opcode) throws IOException {
    assertEquals(0x80 | opcode.getCode(), input.readUnsignedByte());
    int length = input.readUnsignedByte(); assertEquals(0, length & 128);
    long actual = length == 126 ? input.readUnsignedShort() : length == 127 ? input.readLong() : length;
    byte[] received = new byte[(int) actual]; input.readFully(received); return received;
  }

  private interface Exchange {
    void run(DataInputStream input, OutputStream output) throws Exception;
  }

  private void exchange(WebsocketServerConfig ws, Exchange exchange) throws Exception {
    IWebSocketHandler echo = new IWebSocketHandler() {
      public HttpResponse handshake(HttpRequest r,HttpResponse p,ChannelContext x) { return p; }
      public void onAfterHandshaked(HttpRequest r,HttpResponse p,ChannelContext x) {}
      public Object onBytes(WebSocketRequest r,byte[] b,ChannelContext x) { return b; }
      public Object onText(WebSocketRequest r,String s,ChannelContext x) { return s; }
      public Object onClose(WebSocketRequest r,byte[] b,ChannelContext x) { return null; }
    };
    ServerTioConfig config = new ServerTioConfig("pooled-websocket-test");
    config.setWorkerThreads(1); config.heartbeatTimeout = 0;
    config.setServerAioHandler(new WebsocketServerAioHandler(ws, echo));
    config.setServerAioListener(new WebSocketServerAioListener());
    TioServer server = new TioServer(config); server.start("127.0.0.1", 0);
    try (Socket socket = new Socket()) {
      socket.connect(server.getServerSocketChannel().getLocalAddress()); socket.setSoTimeout(5000);
      OutputStream output = socket.getOutputStream(); DataInputStream input = new DataInputStream(socket.getInputStream());
      output.write(("GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
          + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      output.flush(); assertTrue(line(input).contains(" 101 "));
      while (!line(input).isEmpty()) {}
      exchange.run(input, output);
    } finally { server.stop(); }
  }
  private static String line(InputStream input) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int n; (n = input.read()) != '\n';) {
      if (n < 0) throw new EOFException(); if (n != '\r') bytes.write(n);
      if (bytes.size() > 8192) throw new IOException("Unexpected response header size");
    }
    return bytes.toString("US-ASCII");
  }
}
