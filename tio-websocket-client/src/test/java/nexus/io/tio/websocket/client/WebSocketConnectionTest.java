package nexus.io.tio.websocket.client;

import static org.testng.Assert.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.Deflater;
import org.testng.annotations.Test;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.websocket.common.*;

public class WebSocketConnectionTest {
  private interface Peer { void run(DataInputStream in, DataOutputStream out) throws Exception; }
  private interface Client { void run(WebSocketConnection ws, URI uri) throws Exception; }

  private static void exchange(Proxy.Type type, Peer peer, Client client) throws Exception {
    try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      server.setSoTimeout(4000);
      FutureTask<Void> task = new FutureTask<>(() -> {
        try (Socket socket = server.accept()) {
          socket.setSoTimeout(4000);
          peer.run(new DataInputStream(socket.getInputStream()), new DataOutputStream(socket.getOutputStream()));
        }
        return null;
      });
      new Thread(task).start();
      boolean direct = type == Proxy.Type.DIRECT;
      Proxy proxy = direct ? Proxy.NO_PROXY : new Proxy(type, server.getLocalSocketAddress());
      URI uri = URI.create("ws://" + (direct ? "127.0.0.1:" + server.getLocalPort() : "example.invalid:81") + "/a%2Fb?x=%3F");
      try (WebSocketConnection ws = new WebSocketConnection(proxy, 8192)) { client.run(ws, uri); }
      task.get(5, TimeUnit.SECONDS);
    }
  }

  @SuppressWarnings("deprecation")
  private static String request(DataInputStream in) throws IOException {
    assertEquals(in.readLine(), "GET /a%2Fb?x=%3F HTTP/1.1");
    String key = null;
    for (String line; !(line = in.readLine()).isEmpty();) {
      assertFalse(line.startsWith("Proxy-Authorization:"));
      if (line.startsWith("Sec-WebSocket-Key: ")) key = line.substring(19);
    }
    assertEquals(Base64.getDecoder().decode(key).length, 16);
    return key;
  }

  private static String upgrade(String key) {
    return "HTTP/1.1 101 Switching Protocols\r\nConnection: keep-alive, Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: "
        + WebSocketHandshake.accept(key) + "\r\n";
  }

  @Test public void fragmentedMessageInterleavesPingAndCloseAfterUpgrade() throws Exception {
    assertEquals(WebSocketHandshake.accept("dGhlIHNhbXBsZSBub25jZQ=="), "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
    exchange(Proxy.Type.DIRECT, (in, out) -> {
      out.writeBytes(upgrade(request(in)) + "\r\n\001\001a\211\001p\200\001b\210\002\003\350");
      for (int op : new int[]{0x8a, 0x88}) {
        assertEquals(in.readUnsignedByte(), op);
        int n = in.readUnsignedByte();
        assertEquals(n, op == 0x8a ? 129 : 130);
        byte[] mask = new byte[4]; in.readFully(mask);
        assertEquals((in.readByte() ^ mask[0]) & 255, op == 0x8a ? 112 : 3);
        if (op == 0x88) assertEquals((in.readByte() ^ mask[1]) & 255, 232);
      }
    }, (ws, uri) -> {
      assertEquals(ws.connect(uri, Collections.emptyMap(), null, true, s -> false).status, 101);
      assertEquals(new String(ws.read().getBody(), StandardCharsets.UTF_8), "ab");
      assertNull(ws.read());
    });
  }

  @Test public void takeoverSurvivesPlainFramesAndEnforcesInflatedLimit() throws Exception {
    byte[] source = new byte[8192]; new Random(7).nextBytes(source);
    Deflater encoder = new Deflater(6, true);
    byte[][] frames = new byte[2][];
    try {
      for (int i = 0; i < frames.length; i++) {
        byte[] buffer = new byte[16384]; encoder.setInput(source);
        int len = encoder.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH);
        frames[i] = Arrays.copyOf(buffer, len - 4);
      }
    } finally { encoder.end(); }
    assertTrue(frames[1].length < 128);
    for (String extension : new String[]{"permessage-deflate", "permessage-deflate; client_no_context_takeover"}) {
      try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(extension)) {
        assertEquals(decoder.decode(frames[0], 8192), source);
        WebSocketMessageDecoder.ClientReader reader = new WebSocketMessageDecoder.ClientReader();
        DataInputStream plain = new DataInputStream(new ByteArrayInputStream(new byte[]{(byte) 0x82, 1, 1}));
        assertEquals(reader.read(plain, 8192, decoder).getBody(), new byte[]{1});
        assertEquals(decoder.decode(frames[1], 8192), source);
        expectThrows(TioDecodeException.class, () -> decoder.decode(frames[1], 8191));
      }
    }
    try (PerMessageDeflate.ClientDecoder decoder = new PerMessageDeflate.ClientDecoder(PerMessageDeflate.PARAMETERS)) {
      assertEquals(decoder.decode(frames[0], 8192), source);
      expectThrows(TioDecodeException.class, () -> decoder.decode(frames[1], 8192));
    }
    expectThrows(TioDecodeException.class, () -> new PerMessageDeflate.ClientDecoder("permessage-deflate, unknown"));
  }

  @Test public void rejectsMaskedNonMinimalOrOversizedFramesBeforePayload() {
    for (byte[] wire : new byte[][]{{-127, -127}, {-127, 126, 0, 5}, {1, 2, 1, 2, -128, 2}, {-128, 0}, {-63, 0}}) {
      DataInputStream in = new DataInputStream(new ByteArrayInputStream(wire));
      expectThrows(TioDecodeException.class, () -> new WebSocketMessageDecoder.ClientReader().read(in, 3, null));
    }
  }

  @Test public void rejectsInvalidTextAndCloseReason() throws Exception {
    for (String frame : new String[]{"\201\001\377", "\210\001x", "\210\003\003\350\377"}) {
      exchange(Proxy.Type.DIRECT, (in, out) -> out.writeBytes(upgrade(request(in)) + "\r\n" + frame), (ws, uri) -> {
        ws.connect(uri, Collections.emptyMap(), null, false, s -> false);
        expectThrows(IOException.class, ws::read);
      });
    }
  }

  @SuppressWarnings("deprecation")
  @Test public void connectCredentialsStayInTunnelAndChunkedRefusalIsReadable() throws Exception {
    exchange(Proxy.Type.HTTP, (in, out) -> {
      assertEquals(in.readLine(), "CONNECT example.invalid:81 HTTP/1.1");
      assertEquals(in.readLine(), "Host: example.invalid:81");
      assertEquals(in.readLine(), "Proxy-Authorization: Basic fixture");
      assertEquals(in.readLine(), "");
      out.writeBytes("HTTP/1.1 200 Connected\r\n\r\n");
      request(in);
      out.writeBytes("HTTP/1.1 404 Error\r\nTransfer-Encoding: chunked\r\nRetry-After: 8\r\n\r\n3;a=b\r\nnot\r\n5\r\nfound\r\n0\r\n\r\n");
    }, (ws, uri) -> {
      WebSocketConnection.Upgrade result = ws.connect(uri, Collections.singletonMap("Proxy-Authorization", "bad"), "Basic fixture", false, s -> false);
      assertEquals(result.status, 404);
      assertEquals(result.headers.get("retry-after"), "8");
      assertEquals(result.body, "notfound");
    });
  }

  @Test public void slowChunkMetadataCannotHoldRejectionOpen() throws Exception {
    exchange(Proxy.Type.DIRECT, (in, out) -> {
      request(in);
      out.writeBytes("HTTP/1.1 400 Bad\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nx\r\n1;");
      for (int i = 0; i < 30; i++) {
        try { out.writeByte('a'); } catch (IOException closed) { break; }
        Thread.sleep(50);
      }
    }, (ws, uri) -> {
      long start = System.nanoTime();
      WebSocketConnection.Upgrade result = ws.connect(uri, Collections.emptyMap(), null, false, s -> false);
      assertEquals(result.status, 400);
      assertEquals(result.body, "x");
      assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1));
    });
  }

  @Test public void socksLeavesDnsToProxyAndBoundsErrorBody() throws Exception {
    exchange(Proxy.Type.SOCKS, (in, out) -> {
      assertEquals(in.readUnsignedByte(), 5);
      in.readFully(new byte[in.readUnsignedByte()]); out.writeShort(0x0500);
      assertEquals(in.readInt(), 0x05010003);
      byte[] name = new byte[in.readUnsignedByte()]; in.readFully(name);
      assertEquals(new String(name, StandardCharsets.US_ASCII), "example.invalid");
      assertEquals(in.readUnsignedShort(), 81);
      out.write(new byte[]{5,0,0,1,127,0,0,1,0,81});
      request(in);
      out.writeBytes("HTTP/1.1 400 Bad\r\nContent-Length: 1000000000\r\n\r\n");
      out.write(new byte[65536]);
    }, (ws, uri) -> assertEquals(ws.connect(uri, Collections.emptyMap(), null, true, s -> false).body.length(), 65536));
  }

  @Test public void rejectsInvalidUpgradeOrUnsolicitedExtension() throws Exception {
    for (boolean badKey : new boolean[]{true, false}) {
      exchange(Proxy.Type.DIRECT, (in, out) -> {
        String key = request(in);
        out.writeBytes((badKey ? upgrade("bad") : upgrade(key) + "Sec-WebSocket-Extensions: permessage-deflate\r\n") + "\r\n");
      }, (ws, uri) -> expectThrows(ProtocolException.class, () -> ws.connect(uri, Collections.emptyMap(), null, false, s -> false)));
    }
  }
}
