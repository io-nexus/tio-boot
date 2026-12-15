package nexus.io.tio.websocket.client;

import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import nexus.io.tio.core.pool.EncodedBuffer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.reactivex.subjects.Subject;
import nexus.io.aio.Packet;
import nexus.io.tio.client.intf.ClientAioHandler;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.TioConfig;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.http.common.HttpRequest;
import nexus.io.tio.http.common.HttpResponse;
import nexus.io.tio.websocket.client.httpclient.HttpRequestEncoder;
import nexus.io.tio.websocket.client.httpclient.HttpResponseDecoder;
import nexus.io.tio.websocket.common.Opcode;
import nexus.io.tio.websocket.common.WebSocketMessageDecoder;
import nexus.io.tio.websocket.common.WebSocketClientEncoder;
import nexus.io.tio.websocket.common.WebSocketPacket;
import nexus.io.tio.websocket.common.WebSocketResponse;
import nexus.io.tio.websocket.common.WebSocketSessionContext;

public class WebscoketClientAioHander implements ClientAioHandler {
  private static final Logger log = LoggerFactory.getLogger(WebscoketClientAioHander.class);

  @Override
  public Packet heartbeatPacket(ChannelContext ctx) {
    return null;
  }

  @Override
  public Packet decode(ByteBuffer buffer, int limit, int position, int readableLength, ChannelContext ctx)
      throws TioDecodeException {
    WebSocketSessionContext session = (WebSocketSessionContext) ctx.get();
    if (!session.isHandshaked()) {
      HttpResponse response = HttpResponseDecoder.decode(buffer, limit, position, readableLength, ctx);
      session.setHandshakeResponse(response);
      return response;
    }
    int max = session.isPerMessageDeflate() ? WebSocketPacket.MAX_BODY_LENGTH : Integer.MAX_VALUE;
    WebSocketResponse packet = WebSocketMessageDecoder.decode(buffer, ctx, max, new WebSocketResponse());
    if (packet != null && packet.isWsEof() && packet.getWsOpcode() == Opcode.TEXT) {
      try {
        packet.setWsBodyText(new String(packet.getBody(), session.getHandshakeRequest().getCharset()));
      } catch (UnsupportedEncodingException e) {
        log.error(e.toString(), e);
      }
    }
    return packet;
  }

  @Override
  public EncodedBuffer encodeBuffer(Packet packet, TioConfig tioConfig, ChannelContext ctx) {
    if (getClass() != WebscoketClientAioHander.class)
      return ClientAioHandler.super.encodeBuffer(packet, tioConfig, ctx);
    if (packet instanceof HttpRequest) return HttpRequestEncoder.encodeBuffer((HttpRequest) packet, tioConfig, ctx);
    return WebSocketClientEncoder.encodeBuffer((WebSocketPacket) packet, tioConfig, ctx);
  }

  @Override
  public ByteBuffer encode(Packet packet, TioConfig tioConfig, ChannelContext ctx) {
    WebSocketSessionContext session = (WebSocketSessionContext) ctx.get();
    if (!session.isHandshaked() && packet instanceof HttpRequest) {
      try {
        return HttpRequestEncoder.encode((HttpRequest) packet, tioConfig, ctx);
      } catch (UnsupportedEncodingException e) {
        log.error(e.toString());
        return null;
      }
    }
    try {
      return WebSocketClientEncoder.encode((WebSocketPacket) packet, tioConfig, ctx);
    } catch (Exception e) {
      log.error(e.toString());
      return null;
    }
  }

  @Override
  public void handler(Packet packet, ChannelContext ctx) throws Exception {
    if (packet instanceof WebSocketPacket) {
      WebSocketPacket wsPacket = (WebSocketPacket) packet;
      if (!wsPacket.isWsEof()) {
        return;
      }
    }
    @SuppressWarnings("unchecked")
    Subject<Packet> packetPublisher = (Subject<Packet>) ctx.getAttribute(WebSocketImpl.packetPublisherKey);
    packetPublisher.onNext(packet);
  }
}
