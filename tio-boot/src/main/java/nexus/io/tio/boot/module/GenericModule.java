package nexus.io.tio.boot.module;

import nexus.io.tio.http.server.router.HttpRequestRouter;

/** A service that can run on its own or contribute routes to a shared server. */
public interface GenericModule {
  String serviceName();

  int defaultPort();

  /** After local configuration is loaded, before the server captures its listeners. */
  default void beforeStart() {
  }

  void config(HttpRequestRouter router) throws Exception;
}
