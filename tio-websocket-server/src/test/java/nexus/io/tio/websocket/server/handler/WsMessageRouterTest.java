package nexus.io.tio.websocket.server.handler;

import junit.framework.TestCase;

public class WsMessageRouterTest extends TestCase {
  public void testNumericStringAndReplacement() {
    WsMessageRouter<StringBuilder, String> router = new WsMessageRouter<>();
    StringBuilder session = new StringBuilder();
    router.register(15, (ctx, s, data) -> s.append(data));
    assertTrue(router.dispatch("15", null, session, () -> "ack"));
    router.register(15, (ctx, s, data) -> s.append(':').append(data));
    assertTrue(router.dispatch(15, null, session, () -> "new"));
    assertEquals("ack:new", session.toString());
  }

  public void testUnknownTypesSkipPayload() {
    WsMessageRouter<Object, Object> router = new WsMessageRouter<>();
    for (Object type : new Object[] { null, "bad", 999, "2147483648" }) {
      assertFalse(router.dispatch(type, null, null, () -> { throw new AssertionError(); }));
    }
  }
}
