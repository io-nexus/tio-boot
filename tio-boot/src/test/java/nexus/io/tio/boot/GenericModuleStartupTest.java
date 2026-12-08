package nexus.io.tio.boot;

import static org.junit.Assert.*;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import nexus.io.constants.ServerConfigKeys;
import nexus.io.context.Context;
import nexus.io.jfinal.aop.context.AopContext;
import nexus.io.tio.boot.module.GenericModule;
import nexus.io.tio.boot.module.ModuleConfiguration;
import nexus.io.tio.http.server.router.HttpRequestRouter;
import nexus.io.tio.utils.environment.EnvUtils;

public class GenericModuleStartupTest {
  // Environment and server state are process-wide, just as they are for real main classes.
  @Test
  public void moduleEntrypoints() throws Exception {
    for (String mode : Arrays.asList("single", "override", "aggregate", "one-in-array", "legacy")) {
      Process child = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
          "-cp", System.getProperty("java.class.path"), GenericModuleStartupTest.class.getName(), mode)
          .inheritIO().start();
      try {
        assertTrue(mode + " timed out", child.waitFor(30, TimeUnit.SECONDS));
        assertEquals(mode, 0, child.exitValue());
      } finally {
        child.destroyForcibly();
      }
    }
  }

  private static final List<String> calls = new ArrayList<>();
  private static HttpRequestRouter shared;

  public static class Application implements ModuleConfiguration {
    private final List<String> events;

    private Application(List<String> events) {
      this.events = events;
    }

    public void beforeStart() {
      events.add("app");
    }

    public void beforeModules(HttpRequestRouter router, GenericModule[] modules) {
      events.add("before:" + modules.length);
      shared = router;
    }

    public void afterModules(HttpRequestRouter router) {
      assertSame(shared, router);
      events.add("after");
    }
  }

  private static GenericModule module(final String name) {
    return new GenericModule() {
      public String serviceName() { return name; }
      public int defaultPort() { return 18123; }
      public void beforeStart() { calls.add("start:" + name); }
      public void config(HttpRequestRouter router) {
        assertNotNull(router);
        assertSame(shared, router);
        calls.add("config:" + name);
      }
    };
  }

  public static void main(String[] scenario) {
    String mode = scenario[0];
    String noListen = "--" + ServerConfigKeys.SERVER_LISTENING_ENABLE + "=false";
    GenericModule first = module("first");
    List<Class<?>> scannedSources = new ArrayList<>();
    AopContext.me().setComponentScanner((sources, print) -> {
      assertEquals(1, sources.length);
      scannedSources.add(sources[0]);
      return new ArrayList<>();
    });
    Context context;
    if ("legacy".equals(mode)) {
      context = TioApplication.run(Application.class, () -> calls.add("legacy"), new String[] { noListen });
      assertEquals(Arrays.asList("legacy"), calls);
    } else if ("single".equals(mode) || "override".equals(mode)) {
      boolean override = "override".equals(mode);
      context = override
          ? TioApplication.run(GenericModuleStartupTest.class, new Application(calls), first,
              new String[] { noListen, "--server.port=18222", "--app.name=custom" })
          : TioApplication.run(new Application(calls), first, new String[] { noListen });
      assertEquals(override ? 18222 : 18123, context.getPort());
      assertEquals(override ? "custom" : "first", EnvUtils.get("app.name"));
      assertEquals(Arrays.asList("app", "start:first", "before:1", "config:first", "after"), calls);
    } else {
      boolean two = "aggregate".equals(mode);
      GenericModule[] modules = two ? new GenericModule[] { first, module("second") } : new GenericModule[] { first };
      context = two ? TioApplication.run(new Application(calls), modules, new String[] { noListen })
          : TioApplication.run(GenericModuleStartupTest.class, new Application(calls), modules, new String[] { noListen });
      assertEquals(80, context.getPort());
      assertNull(EnvUtils.get("app.name"));
      assertEquals(two ? Arrays.asList("app", "start:first", "start:second", "before:2", "config:first", "config:second", "after")
          : Arrays.asList("app", "start:first", "before:1", "config:first", "after"), calls);
    }
    if ("legacy".equals(mode)) {
      assertEquals(Arrays.asList(Application.class), scannedSources);
    } else if ("override".equals(mode) || "one-in-array".equals(mode)) {
      assertEquals(Arrays.asList(GenericModuleStartupTest.class), scannedSources);
    } else {
      assertTrue(scannedSources.isEmpty());
    }
    context.close();
    System.exit(0);
  }
}
