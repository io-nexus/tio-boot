package nexus.io.tio.boot.module;

import nexus.io.tio.http.server.router.HttpRequestRouter;

/** Process-wide startup hooks, independent of the optional component scan source. */
public interface ModuleConfiguration {
  default void beforeStart() {
  }

  default void beforeModules(HttpRequestRouter router, GenericModule[] modules) throws Exception {
  }

  default void afterModules(HttpRequestRouter router) throws Exception {
  }
}
