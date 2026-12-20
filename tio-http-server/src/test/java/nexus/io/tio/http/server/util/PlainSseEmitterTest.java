package nexus.io.tio.http.server.util;

import junit.framework.TestCase;
import nexus.io.http.common.sse.SsePacket;
import nexus.io.tio.http.common.HttpResponse;
import nexus.io.tio.server.ServerChannelContext;
import nexus.io.tio.server.ServerTioConfig;

public class PlainSseEmitterTest extends TestCase {
  public void testHeaderDisablesAutoSendEvenOnDisconnect() {
    HttpResponse response = new HttpResponse();
    assertFalse(SseEmitter.openSse(null, response));
    assertTrue(response.isStream());
    assertFalse(response.isSend());
  }

  public void testDisconnectedStates() {
    ServerChannelContext context = new ServerChannelContext(new ServerTioConfig("sse"));
    SsePacket packet = new SsePacket("value");
    context.isClosed = true;
    assertFalse(SseEmitter.sendSse(context, packet));
    context.isClosed = false;
    context.isWaitingClose = true;
    assertFalse(SseEmitter.sendSse(context, packet));
    context.isWaitingClose = false;
    context.isRemoved = true;
    assertFalse(SseEmitter.sendSse(context, packet));
  }
}
