# Tio-Boot
[English](readme.md) | [中文](readme_cn.md)
## Repository
[gitee](https://gitee.com/ppnt/tio-boot) |
[github](https://github.com/io-nexus/tio-boot)

## Document
[Document](https://tio-boot.com/) | [Document China](https://tio-boot.cn) | [Other](https://tio-boot.zeabur.app/)  


## Overview

### HTTP routing in 2.1.6

`add(path, handler)` now registers GET, POST, PUT and DELETE. The framework automatically handles OPTIONS (including `OPTIONS *`) and suppresses response content for HEAD, which falls back to GET. Use `options(...)` or `head(...)` to customize these methods; PATCH requires explicit registration. See the [routing and migration guide (Chinese)](tio-boot/doc/http-method-routing.md).

Tio-Boot is a new generation Java web development framework that is faster, smaller, and simpler! It offers 2 to 3 times higher concurrency, saves 1/3 to 1/2 of memory, starts up 5 to 10 times faster, and reduces package size by 1/2 to 1/10. Built on Java AIO, Tio-Boot enables a 2-core 4G Linux server to handle tens of thousands of concurrent connections.

### WebSocket receive limit (2.1.9)

`server.websocket.max-message-size` caps both a single frame and the reassembled message in bytes (default `524288`, valid range `1`–`2147483633`). For example, set `server.websocket.max-message-size=33554432` for 32 MiB. Standalone servers can call `WebsocketServerConfig.setMaxMessageSize(int)`. The server closes oversized messages with code 1009 and answers PING with PONG, including between fragments.

### WebSocket compression (2.1.9)

Servers and clients negotiate RFC 7692 `permessage-deflate` during the handshake by default, using an independent 32 KiB window per message (`client_no_context_takeover`, `server_no_context_takeover`). Decompressed messages remain bounded by `server.websocket.max-message-size`. Disable it on the server with `server.websocket.permessage-deflate=false` or `WebsocketServerConfig.setPerMessageDeflate(boolean)`, and on the client with `WebsocketClientConfig.setPerMessageDeflate(boolean)`. Smaller compression windows are not supported and offers requesting them are rejected.

### Key Features

1. **Based on Java AIO and T-IO:** Utilizes Java asynchronous I/O and T-IO for high efficiency.
2. **Incorporates Spring-Boot Configuration Principles:** Supports commonly used Spring-Boot annotations without using Spring's IOC and AOP.
3. **Integrates JFinal AOP:** Supports DI, IOC, and AOP for dependency injection.
4. **Includes JFinal Enjoy Template Engine and Active Record:** Provides support for database operations and template engine.
5. **Supports Common Web Components:** Includes interceptors, WebSocket, handlers, and controllers.

### Slogan

Simplicity, ease of use, rapid development, and fast execution.

### Philosophy

Striving for simplicity, returning to basics, staying lightweight, and developing efficiently.

## Pros and Cons

### Advantages

1. **No Servlet:** Uses Java AIO for network connections, supporting asynchronous, non-blocking, and high performance.
2. **Multi-Protocol Support:** Supports UDP, TCP, HTTP, and WebSocket on a single port.
3. **Compatible with Embedded Devices:** Can run on Android systems.
4. **Fast Startup and Small Size:** When providing HTTP service only, the packaged JAR file is 3MB, with a startup time of 300ms.
5. **Hot Reload Support in Development Environment:** When used with `hotswap-classloader`, it enables reloading within 20ms without restarting the application, significantly improving development efficiency.
6. **Supports Compilation into Binary Files:** Can be compiled into binary files using GraalVM.

### Resource Optimization

1. **Memory Usage Halved**
2. **Server Count Halved**

### T-IO Performance Metrics

1. **Performance Test 1:** 1.9G memory stably supports 300,000 TCP long connections. [Details](https://www.tiocloud.com/61)
2. **Performance Test 2:** T-IO achieves 10.51 million chat messages per second. [Details](https://www.tiocloud.com/41)
3. **Performance Test 3:** Comparison test results between Netty and T-IO. [Details](https://www.tiocloud.com/154)

### Disadvantages

1. **High Learning Curve:** Requires a solid programming foundation to understand related concepts.

Tio-Boot offers developers a high-performance and efficient development tool. However, due to its complex concepts and steep learning curve, a deep programming background is necessary to fully leverage its advantages.

## Quick Start

This source tree uses `nexus.io:tio-boot:2.1.9`. If a cached JAR lacks the new APIs, install the current `java-model` sources and then this repository with JDK 8. Use [nexus-bom](https://github.com/io-nexus/nexus-bom) for version management.

Add the following to your `pom.xml`:
```xml
<properties>
  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  <java.version>1.8</java.version>
  <maven.compiler.source>${java.version}</maven.compiler.source>
  <maven.compiler.target>${java.version}</maven.compiler.target>
  <tio-boot.version>2.1.9</tio-boot.version>
  <jfinal-aop.version>1.4.0</jfinal-aop.version>
</properties>
<dependencies>
  <dependency>
    <groupId>nexus.io</groupId>
    <artifactId>tio-boot</artifactId>
    <version>${tio-boot.version}</version>
  </dependency>
  <dependency>
    <groupId>nexus.io</groupId>
    <artifactId>jfinal-aop</artifactId>
    <version>${jfinal-aop.version}</version>
  </dependency>  
</dependencies>
```

### Sample Code
```java
package demo;

import nexus.io.model.body.RespBodyVo;
import nexus.io.tio.boot.TioApplication;
import nexus.io.tio.boot.http.TioRequestContext;
import nexus.io.tio.boot.server.TioBootServer;

public class HelloApp {
  public static void main(String[] args) {
    TioApplication.run(HelloApp.class, () -> {
      TioBootServer.me().getRequestRouter().get("/health",
          request -> TioRequestContext.getResponse().setJson(RespBodyVo.ok("hello")));
    }, args);
  }
}
```

Send `GET /health` after startup. To generate a complete JDK 21 project, see [tio-boot-generator](https://github.com/io-nexus/tio-boot-generator).

### SSE and WebSocket (2.1.9)

Use `SseEmitter.openSse` and `sendSse` for non-chunked SSE. Stop producing events if sending returns `false`. Use `WsMessageRouter` for dispatch by message type and the optional [tio-boot-websocket-redis](https://github.com/io-nexus/tio-boot-extensions) for cross-instance delivery. `PublicHttpUrls` provides HTTP(S) URL and resolved-address checks; check redirect targets separately.

## FAQ
If you encounter any issues while using Tio-Boot, feel free to reach out using the contact information provided below.

## Contribution Guide
Feel free to fork the repository and submit a pull request.

## License
[MIT License](LICENSE)

## Contact Information
- WeChat: jdk131219
- Email: litongjava@qq.com

