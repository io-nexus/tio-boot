package nexus.io.tio.websocket.common;

import java.nio.ByteBuffer;
import nexus.io.tio.core.ChannelContext;
import nexus.io.tio.core.exception.TioDecodeException;

public class WebSocketClientDecoder {
  public static WebSocketResponse decode(ByteBuffer buf, ChannelContext channelContext) throws TioDecodeException {
    return WebSocketServerDecoder.frame(buf, channelContext, Integer.MAX_VALUE, 0, new WebSocketResponse());
  }
}
