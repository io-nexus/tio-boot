package nexus.io.tio.http.server.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import nexus.io.http.common.sse.ChunkedPacket;
import nexus.io.http.common.sse.SsePacket;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.Tio;
import nexus.io.tio.http.common.HttpResponse;
import nexus.io.tio.http.common.encoder.ChunkEncoder;
import nexus.io.tio.http.common.sse.SseFrameReader;

public class SseEmitter {

  public static String LFLF = "\n\n";

  /** Send a non-chunked SSE response header once. The caller owns the stream thereafter. */
  public static boolean openSse(ChannelContext context, HttpResponse response) {
    response.addServerSentEventsHeader();
    response.setSend(false);
    return connected(context) && Tio.bSend(context, response) && connected(context);
  }

  /** Send the event directly, without HTTP chunk framing. Stop producing on false. */
  public static boolean sendSse(ChannelContext context, SsePacket packet) {
    return connected(context) && Tio.bSend(context, packet) && connected(context);
  }

  private static boolean connected(ChannelContext context) {
    return context != null && !context.isClosed && !context.isRemoved && !context.isWaitingClose;
  }

  public static boolean pushSSEChunk(ChannelContext channelContext, String string) {
    String text = "data:" + string + LFLF;
    return pushChunk(channelContext, text.getBytes(StandardCharsets.UTF_8));
  }

  public static boolean pushSSEChunk(ChannelContext channelContext, String event, String data) {
    StringBuilder sb = new StringBuilder();
    if (event != null) {
      sb.append("event:").append(event).append("\n");
    }
    sb.append("data:").append(data).append(LFLF);
    return pushChunk(channelContext, sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  public static boolean pushChunk(ChannelContext channelContext, byte[] bytes) {
    return Tio.bSend(channelContext, chunkPacket(bytes));
  }

  static ChunkedPacket chunkPacket(byte[] bytes) {
    return wirePacket(ChunkEncoder.encodeChunk(bytes));
  }

  /** Transfer the reader's private HTTP chunk without framing or copying it again. */
  public static boolean pushFrame(ChannelContext channelContext, SseFrameReader.Chunk chunk) {
    return Tio.bSend(channelContext, wirePacket(chunk.wire()));
  }

  private static ChunkedPacket wirePacket(byte[] wire) {
    ChunkedPacket packet = new ChunkedPacket(wire);
    packet.setPreEncodedByteBuffer(ByteBuffer.wrap(wire));
    return packet;
  }

  public static void closeSeeConnection(ChannelContext channelContext) {
    Tio.remove(channelContext, "remove");
  }

  public static void closeChunkConnectionImmediately(ChannelContext channelContext) {
    // 关闭连接
    pushChunk(channelContext, new byte[0]);
    Tio.close(channelContext, "remove");
  }
  public static void closeChunkConnection(ChannelContext channelContext) {
    // 关闭连接
    pushChunk(channelContext, new byte[0]);
    Tio.remove(channelContext, "remove");
  }

}
