package nexus.io.tio.websocket.server.handler;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import nexus.io.tio.core.ChannelContext;

/** Per-application routes; frame decoding and session ownership stay with the caller. */
public final class WsMessageRouter<S, D> {
  public interface Handler<S, D> {
    void process(ChannelContext context, S session, D data);
  }

  private final ConcurrentHashMap<Integer, Handler<S, D>> handlers = new ConcurrentHashMap<>();

  public void register(int type, Handler<S, D> handler) {
    handlers.put(type, handler);
  }

  /** Accept numeric or string type fields. Unknown types never force payload parsing. */
  public boolean dispatch(Object type, ChannelContext context, S session, Supplier<D> data) {
    if (type == null) return false;
    int key;
    try {
      key = Integer.parseInt(type.toString());
    } catch (NumberFormatException invalid) {
      return false;
    }
    Handler<S, D> handler = handlers.get(key);
    if (handler == null) return false;
    handler.process(context, session, data.get());
    return true;
  }
}
