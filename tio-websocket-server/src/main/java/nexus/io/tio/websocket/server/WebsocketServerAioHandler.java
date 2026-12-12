package nexus.io.tio.websocket.server;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import nexus.io.tio.core.pool.EncodedBuffer;
import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import nexus.io.aio.Packet;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.Tio;
import nexus.io.tio.core.TioConfig;
import nexus.io.tio.core.exception.TioDecodeException;
import nexus.io.tio.http.common.HeaderName;
import nexus.io.tio.http.common.HeaderValue;
import nexus.io.tio.http.common.HttpRequest;
import nexus.io.tio.http.common.HttpRequestDecoder;
import nexus.io.tio.http.common.HttpResponse;
import nexus.io.tio.http.common.HttpResponseEncoder;
import nexus.io.tio.http.common.HttpResponseStatus;
import nexus.io.tio.http.common.RequestHeaderKey;
import nexus.io.tio.server.intf.ServerAioHandler;
import nexus.io.tio.utils.base64.Base64Utils;
import nexus.io.tio.utils.digest.Sha1Utils;
import nexus.io.tio.utils.hutool.StrUtil;
import nexus.io.tio.websocket.common.Opcode;
import nexus.io.tio.websocket.common.WebSocketRequest;
import nexus.io.tio.websocket.common.WebSocketResponse;
import nexus.io.tio.websocket.common.WebSocketServerDecoder;
import nexus.io.tio.websocket.common.WebSocketServerEncoder;
import nexus.io.tio.websocket.common.WebSocketSessionContext;
import nexus.io.tio.websocket.server.handler.IWebSocketHandler;

public class WebsocketServerAioHandler implements ServerAioHandler {
  private static Logger log = LoggerFactory.getLogger(WebsocketServerAioHandler.class);
  private static final String NOT_FINAL_WEBSOCKET_PACKET_PARTS = "TIO_N_F_W_P_P";

  private static class Fragments extends ByteArrayOutputStream {
    final Opcode opcode;

    Fragments(Opcode opcode) {
      this.opcode = opcode;
    }
  }

  /**
   * SEC_WEBSOCKET_KEY后缀
   */
  private static final String SEC_WEBSOCKET_KEY_SUFFIX = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

  private static final byte[] SEC_WEBSOCKET_KEY_SUFFIX_BYTES = SEC_WEBSOCKET_KEY_SUFFIX.getBytes();

  private WebsocketServerConfig wsServerConfig;

  private IWebSocketHandler wsMsgHandler;

  /**
   * @param wsServerConfig
   * @param wsMsgHandler
   */
  public WebsocketServerAioHandler(WebsocketServerConfig wsServerConfig, IWebSocketHandler wsMsgHandler) {
    this.wsServerConfig = wsServerConfig;
    this.wsMsgHandler = wsMsgHandler;
  }

  @Override
  public WebSocketRequest decode(ByteBuffer buffer, int limit, int position, int readableLength, ChannelContext channelContext) throws TioDecodeException {
    WebSocketSessionContext wsSessionContext = (WebSocketSessionContext) channelContext.get();
    // int initPosition = buffer.position();

    if (!wsSessionContext.isHandshaked()) {// 尚未握手
      HttpRequest request = HttpRequestDecoder.decode(buffer, limit, position, readableLength, channelContext, wsServerConfig);
      if (request == null) {
        return null;
      }

      HttpResponse httpResponse = upgradeWebSocketProtocol(request, channelContext);
      if (httpResponse == null) {
        throw new TioDecodeException("Failed to upgrade the HTTP protocol to the WebSocket protocol.");
      }

      wsSessionContext.setHandshakeRequest(request);
      wsSessionContext.setHandshakeResponse(httpResponse);

      WebSocketRequest wsRequestPacket = new WebSocketRequest();
      // wsRequestPacket.setHeaders(httpResponse.getHeaders());
      // wsRequestPacket.setBody(httpResponse.getBody());
      wsRequestPacket.setHandShake(true);

      return wsRequestPacket;
    }

    Fragments parts = (Fragments) channelContext.getAttribute(NOT_FINAL_WEBSOCKET_PACKET_PARTS);
    WebSocketRequest packet;
    try {
      packet = WebSocketServerDecoder.decode(buffer, channelContext, wsServerConfig.getMaxMessageSize(), parts == null ? 0 : parts.size());
    } catch (WebSocketServerDecoder.MessageTooLargeException e) {
      // Stop decoding immediately, but let the asynchronous write finish before closing TCP.
      if (channelContext.decodeTask != null) channelContext.decodeTask.close();
      channelContext.setAttribute(NOT_FINAL_WEBSOCKET_PACKET_PARTS, null);
      log.warn("{} {}; closing with 1009", channelContext, e.getMessage());
      byte[] reason = "Message too large".getBytes(StandardCharsets.UTF_8);
      WebSocketResponse close = WebSocketResponse.fromBytes(ByteBuffer.allocate(2 + reason.length).putShort((short) 1009).put(reason).array());
      close.setWsOpcode(Opcode.CLOSE);
      close.setKeepConnection(false);
      if (!Tio.send(channelContext, close)) Tio.remove(channelContext, "WebSocket close write failed");
      return null;
    }
    if (packet == null || packet.getWsOpcode().getCode() >= 8) return packet;
    if ((packet.getWsOpcode() == Opcode.NOT_FIN) != (parts != null)) {
      throw new TioDecodeException("Invalid WebSocket continuation");
    }
    if (!packet.isWsEof() || parts != null) {
      if (parts == null) {
        parts = new Fragments(packet.getWsOpcode());
        channelContext.setAttribute(NOT_FINAL_WEBSOCKET_PACKET_PARTS, parts);
      }
      parts.write(packet.getBody(), 0, packet.getBody().length);
      if (!packet.isWsEof()) return packet;
      channelContext.setAttribute(NOT_FINAL_WEBSOCKET_PACKET_PARTS, null);
      packet.setWsOpcode(parts.opcode);
      packet.setBody(parts.toByteArray());
      packet.setWsBodyLength(parts.size());
    }
    if (packet.getWsOpcode() == Opcode.TEXT) {
      packet.setWsBodyText(new String(packet.getBody(), StandardCharsets.UTF_8));
    }
    return packet;
  }

  @Override
  public EncodedBuffer encodeBuffer(Packet packet, TioConfig tioConfig, ChannelContext channelContext) {
    if (getClass() != WebsocketServerAioHandler.class) return ServerAioHandler.super.encodeBuffer(packet, tioConfig, channelContext);
    WebSocketResponse response = (WebSocketResponse) packet;
    if (response.isHandShake()) {
      WebSocketSessionContext session = (WebSocketSessionContext) channelContext.get();
      return HttpResponseEncoder.encodeBuffer(session.getHandshakeResponse(), tioConfig, channelContext);
    }
    return WebSocketServerEncoder.encodeBuffer(response, tioConfig, channelContext);
  }

  @Override
  public ByteBuffer encode(Packet packet, TioConfig tioConfig, ChannelContext channelContext) {
    WebSocketResponse wsResponse = (WebSocketResponse) packet;

    // 握手包
    if (wsResponse.isHandShake()) {
      WebSocketSessionContext imSessionContext = (WebSocketSessionContext) channelContext.get();
      HttpResponse handshakeResponse = imSessionContext.getHandshakeResponse();
      return HttpResponseEncoder.encode(handshakeResponse, tioConfig, channelContext);
    }

    ByteBuffer byteBuffer = WebSocketServerEncoder.encode(wsResponse, tioConfig, channelContext);
    return byteBuffer;
  }

  /** @return the httpConfig */
  public WebsocketServerConfig getHttpConfig() {
    return wsServerConfig;
  }

  private WebSocketResponse h(WebSocketRequest websocketPacket, byte[] bytes, Opcode opcode, ChannelContext channelContext) throws Exception {
    WebSocketResponse wsResponse = null;
    if (opcode == Opcode.TEXT) {
      String text = websocketPacket.getWsBodyText();
      Object retObj = wsMsgHandler.onText(websocketPacket, text, channelContext);
      String methodName = "onText";
      wsResponse = processRetObj(retObj, methodName, channelContext);
      return wsResponse;
    } else if (opcode == Opcode.BINARY) {
      if (bytes == null || bytes.length == 0) {
        Tio.remove(channelContext, "Incorrect websocket packet, body is empty.");
        return null;
      }
      Object retObj = wsMsgHandler.onBytes(websocketPacket, bytes, channelContext);
      String methodName = "onBytes";
      wsResponse = processRetObj(retObj, methodName, channelContext);
      return wsResponse;
    } else if (opcode == Opcode.PING) {
      WebSocketResponse pong = WebSocketResponse.fromBytes(bytes);
      pong.setWsOpcode(Opcode.PONG);
      return pong;
    } else if (opcode == Opcode.PONG) {
      return null;
    } else if (opcode == Opcode.CLOSE) {
      Object retObj = wsMsgHandler.onClose(websocketPacket, bytes, channelContext);
      String methodName = "onClose";
      wsResponse = processRetObj(retObj, methodName, channelContext);
      return wsResponse;
    } else {
      Tio.remove(channelContext, "Incorrect websocket packet, incorrect Opcode");
      return null;
    }
  }

  @Override
  public void handler(Packet packet, ChannelContext channelContext) throws Exception {

    WebSocketRequest wsRequest = (WebSocketRequest) packet;

    if (wsRequest.isHandShake()) {// 是握手包
      WebSocketSessionContext wsSessionContext = (WebSocketSessionContext) channelContext.get();
      HttpRequest request = wsSessionContext.getHandshakeRequest();
      HttpResponse httpResponse = wsSessionContext.getHandshakeResponse();
      HttpResponse r = wsMsgHandler.handshake(request, httpResponse, channelContext);
      if (r == null) {
        Tio.remove(channelContext, "The business layer does not agree to handshake.");
        return;
      }
      wsSessionContext.setHandshakeResponse(r);

      WebSocketResponse wsResponse = new WebSocketResponse();
      wsResponse.setHandShake(true);
      if (wsResponse.isBlockSend()) {
        Tio.bSend(channelContext, wsResponse);
      } else {
        Tio.send(channelContext, wsResponse);
      }

      wsSessionContext.setHandshaked(true);

      wsMsgHandler.onAfterHandshaked(request, httpResponse, channelContext);
      return;
    }

    if (!wsRequest.isWsEof()) {
      return;
    }

    WebSocketResponse wsResponse = h(wsRequest, wsRequest.getBody(), wsRequest.getWsOpcode(), channelContext);

    if (wsResponse != null) {
      Tio.send(channelContext, wsResponse);
    }

    return;
  }

  private WebSocketResponse processRetObj(Object obj, String methodName, ChannelContext channelContext) throws Exception {
    String charset = channelContext.getTioConfig().getCharset();
    WebSocketResponse wsResponse = null;
    if (obj == null) {
      return null;
    } else {
      if (obj instanceof String) {
        String str = (String) obj;
        wsResponse = WebSocketResponse.fromText(str, charset);
        return wsResponse;
      } else if (obj instanceof byte[]) {
        wsResponse = WebSocketResponse.fromBytes((byte[]) obj);
        return wsResponse;
      } else if (obj instanceof WebSocketResponse) {
        return (WebSocketResponse) obj;
      } else if (obj instanceof ByteBuffer) {
        byte[] bs = ((ByteBuffer) obj).array();
        wsResponse = WebSocketResponse.fromBytes(bs);
        return wsResponse;
      } else {
        log.error("{} {}.{}()方法，只允许返回byte[]、ByteBuffer、WsResponse或null，但是程序返回了{}", channelContext, this.getClass().getName(), methodName, obj.getClass().getName());
        return null;
      }
    }
  }

  /** @param httpConfig the httpConfig to set */
  public void setHttpConfig(WebsocketServerConfig httpConfig) {
    this.wsServerConfig = httpConfig;
  }

  /**
   * 本方法改编自baseio: https://gitee.com/generallycloud/baseio<br>
   * 感谢开源作者的付出
   *
   * @param request
   * @param channelContext
   * @return
   * @author tanyaowu
   */
  public static HttpResponse upgradeWebSocketProtocol(HttpRequest request, ChannelContext channelContext) {
    Map<String, String> headers = request.getHeaders();

    String Sec_WebSocket_Key = headers.get(RequestHeaderKey.Sec_WebSocket_Key);

    if (StrUtil.isNotBlank(Sec_WebSocket_Key)) {
      byte[] Sec_WebSocket_Key_Bytes = null;
      try {
        Sec_WebSocket_Key_Bytes = Sec_WebSocket_Key.getBytes(request.getCharset());
      } catch (UnsupportedEncodingException e) {
        //				log.error(e.toString(), e);
        throw new RuntimeException(e);
      }
      byte[] allBs = new byte[Sec_WebSocket_Key_Bytes.length + SEC_WEBSOCKET_KEY_SUFFIX_BYTES.length];
      System.arraycopy(Sec_WebSocket_Key_Bytes, 0, allBs, 0, Sec_WebSocket_Key_Bytes.length);
      System.arraycopy(SEC_WEBSOCKET_KEY_SUFFIX_BYTES, 0, allBs, Sec_WebSocket_Key_Bytes.length, SEC_WEBSOCKET_KEY_SUFFIX_BYTES.length);

      //			String Sec_WebSocket_Key_Magic = Sec_WebSocket_Key + SEC_WEBSOCKET_KEY_SUFFIX_BYTES;
      byte[] key_array = Sha1Utils.digest(allBs);
      String acceptKey = Base64Utils.encodeToString(key_array);
      HttpResponse httpResponse = new HttpResponse(request);

      httpResponse.setStatus(HttpResponseStatus.C101);

      Map<HeaderName, HeaderValue> respHeaders = new HashMap<>();
      respHeaders.put(HeaderName.Connection, HeaderValue.Connection.Upgrade);
      respHeaders.put(HeaderName.Upgrade, HeaderValue.Upgrade.WebSocket);
      respHeaders.put(HeaderName.Sec_WebSocket_Accept, HeaderValue.from(acceptKey));
      httpResponse.addHeaders(respHeaders);
      return httpResponse;
    }
    return null;
  }
}
