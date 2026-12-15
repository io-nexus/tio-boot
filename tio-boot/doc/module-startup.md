# 单模块与多模块启动

把一组 HTTP 路由写成 `GenericModule`，同一个模块就既能独立提供服务，也能和其他模块共用一个端口。部署方式由 `main` 决定，处理请求的代码不用改。下面的例子适用于已引入 tio-boot 的 Java 工程，不需要数据库。将每段代码保存为与 `public class` 同名的文件，放在同一个 `demo` 包中。

## 单模块：运行一个问候接口

`serviceName()` 和 `defaultPort()` 给出模块独立运行时的默认值；`config(router)` 注册路由。这个例子没有进程级初始化工作，所以直接使用 `ModuleConfiguration` 的默认回调。

```java
package demo;

import nexus.io.tio.boot.TioApplication;
import nexus.io.tio.boot.module.GenericModule;
import nexus.io.tio.boot.module.ModuleConfiguration;
import nexus.io.tio.http.server.router.HttpRequestRouter;
import nexus.io.tio.http.server.util.Resps;

public class GreetingModule implements GenericModule {
  @Override
  public String serviceName() {
    return "greeting";
  }

  @Override
  public int defaultPort() {
    return 18081;
  }

  @Override
  public void config(HttpRequestRouter router) {
    router.get("/hello", request -> Resps.txt(request, "hello"));
  }

  public static void main(String[] args) {
    TioApplication.run(new ModuleConfiguration() {}, new GreetingModule(), args);
  }
}
```

直接运行 `GreetingModule.main`，在另一个终端执行：

```shell
curl -fsS http://127.0.0.1:18081/hello
```

响应正文是 `hello`。如果端口已被占用，给 `main` 传 `--server.port=18083`，再请求新端口即可。

## 多模块：让问候和时钟共用一个端口

保留上面的 `GreetingModule`，再加入以下入口。传入模块数组时，框架为整个数组启动一个服务，不会使用数组中第一个模块的端口。这里用 `setDefault` 设置整合端口，部署时仍可通过配置覆盖。

```java
package demo;

import java.time.Instant;

import nexus.io.tio.boot.TioApplication;
import nexus.io.tio.boot.module.GenericModule;
import nexus.io.tio.boot.module.ModuleConfiguration;
import nexus.io.tio.http.server.router.HttpRequestRouter;
import nexus.io.tio.http.server.util.Resps;
import nexus.io.tio.utils.environment.EnvUtils;

public class CombinedApp {
  public static void main(String[] args) {
    ModuleConfiguration configuration = new ModuleConfiguration() {
      @Override
      public void beforeStart() {
        EnvUtils.setDefault("app.name", "demo-server");
        EnvUtils.setDefault("server.port", "18082");
      }
    };
    GenericModule[] modules = {new GreetingModule(), new ClockModule()};
    TioApplication.run(configuration, modules, args);
  }

  static class ClockModule implements GenericModule {
    @Override
    public String serviceName() {
      return "clock";
    }

    @Override
    public int defaultPort() {
      return 18084;
    }

    @Override
    public void config(HttpRequestRouter router) {
      router.get("/time", request -> Resps.txt(request, Instant.now().toString()));
    }
  }
}
```

只运行 `CombinedApp.main`，不需要先启动 `GreetingModule.main`。下面两个请求分别返回 `hello` 和当前 UTC 时间：

```shell
curl -fsS http://127.0.0.1:18082/hello
curl -fsS http://127.0.0.1:18082/time
```

## 何时使用配置回调和组件扫描

1. 框架读取本地配置后，先调用进程配置的 `beforeStart()`，再按数组顺序调用各模块的 `beforeStart()`。模块需要安装 WebSocket 连接监听器时，可在这里完成。
2. 注册路由时，先调用进程配置的 `beforeModules(router, modules)`。共享连接池、拦截器、健康检查可在这里初始化一次。
3. 接着依次调用各模块的 `config(router)`，最后调用配置的 `afterModules(router)`。需要等所有模块就绪才建立的跨模块引用可以放在最后。

前两个例子都显式注册路由，因此不传扫描入口，框架不调用组件扫描器。若同一个应用还有注解组件，可保留原来的模块和配置，单独指定扫描入口。以下入口复用第一个示例的 `GreetingModule`，并以 `demo` 包作为默认扫描范围：

```java
package demo;

import nexus.io.annotation.AComponentScan;
import nexus.io.tio.boot.TioApplication;
import nexus.io.tio.boot.module.ModuleConfiguration;

@AComponentScan
public class ScannedApp {
  public static void main(String[] args) {
    TioApplication.run(ScannedApp.class, new ModuleConfiguration() {}, new GreetingModule(), args);
  }
}
```

停止独立问候服务后再运行 `ScannedApp.main`，或用 `--server.port` 指定另一个端口。传入的 `Class` 用于扫描，配置对象由调用方直接构造，入口类不必实现配置接口。
