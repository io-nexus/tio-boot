package nexus.io.tio.websocket.server;

import nexus.io.tio.http.common.HttpConfig;
import nexus.io.tio.websocket.common.WebSocketPacket;

/**
 * @author tanyaowu
 * 2017年6月28日 下午2:42:59
 */
public class WebsocketServerConfig extends HttpConfig {
  public static final String MAX_MESSAGE_SIZE_KEY = "server.websocket.max-message-size";
  public static final String PER_MESSAGE_DEFLATE_KEY = "server.websocket.permessage-deflate";
  private boolean perMessageDeflate = true;

  public boolean isPerMessageDeflate() {
    return perMessageDeflate;
  }

  public void setPerMessageDeflate(boolean enabled) {
    perMessageDeflate = enabled;
  }

  private int maxMessageSize = WebSocketPacket.MAX_BODY_LENGTH;

  public int getMaxMessageSize() {
    return maxMessageSize;
  }

  public void setMaxMessageSize(int bytes) {
    // The decoder buffers a whole frame including its extended length and mask.
    if (bytes < 1 || bytes > Integer.MAX_VALUE - 14) {
      throw new IllegalArgumentException(MAX_MESSAGE_SIZE_KEY + " must be between 1 and 2147483633 bytes");
    }
    maxMessageSize = bytes;
  }

  public WebsocketServerConfig(Integer bindPort, boolean useSession) {
    super(bindPort, useSession);
  }

  public WebsocketServerConfig(Integer bindPort) {
    super(bindPort, true);
  }

}
