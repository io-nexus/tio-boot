# Tio-Boot
[English](readme.md) | [中文](readme_cn.md)
## 开源地址
[gitee](https://gitee.com/ppnt/tio-boot) | 
[github](https://github.com/io-nexus/tio-boot)

## 官网文档
[官网文档](https://tio-boot.com/) | [中文官网](https://tio-boot.cn) | [备用地址](https://tio-boot.zeabur.app/)  

## 概述

### 2.1.6 HTTP 路由变更

`add(path, handler)` 默认注册 GET、POST、PUT、DELETE；框架自动处理 OPTIONS（含 `OPTIONS *`）及 HEAD 的无响应体语义，也可通过 `options(...)`、`head(...)` 定制。详见 [方法路由与升级说明](tio-boot/doc/http-method-routing.md)。

Tio-Boot 是新一代 Java Web 开发框架：更快、更小、更简单！它提供 2 到 3 倍的高并发，节省 1/3 到 1/2 的内存，启动速度快 5 到 10 倍，打包体积可缩小到原来的 1/2 到 1/10。Tio-Boot 基于 Java AIO 构建，能够让一台 2 核 4G 的 Linux 服务器处理上万的并发连接。

### WebSocket 接收上限（2.1.9）

`server.websocket.max-message-size` 同时限制单帧和分片合并后的消息大小，单位为字节，默认 `524288`，取值范围 `1`–`2147483633`。例如 `server.websocket.max-message-size=33554432` 表示 32 MiB。独立服务器可调用 `WebsocketServerConfig.setMaxMessageSize(int)`。消息超限时服务器以 1009 关闭连接，分片之间的 PING 也会收到 PONG。

### WebSocket 压缩（2.1.9）

服务器与客户端默认在握手时协商 RFC 7692 `permessage-deflate`，使用每条消息独立的 32 KiB 窗口（`client_no_context_takeover`、`server_no_context_takeover`），收到的压缩消息在解压时仍受 `server.websocket.max-message-size` 限制。服务器可通过 `server.websocket.permessage-deflate=false` 或 `WebsocketServerConfig.setPerMessageDeflate(boolean)` 关闭；客户端可通过 `WebsocketClientConfig.setPerMessageDeflate(boolean)` 关闭。不支持更小的压缩窗口，此类扩展提议会被拒绝。

### 主要特点

1. **基于 Java AIO 和 T-IO:** 利用 Java 异步 I/O 和 T-IO 提供高效性能。
2. **引入 Spring-Boot 配置理念:** 支持常用的 Spring-Boot 注解，但不使用 Spring 的 IOC 和 AOP。
3. **集成 JFinal AOP:** 用于支持依赖注入 (DI)、控制反转 (IOC) 和面向切面编程 (AOP)。
4. **集成 JFinal Enjoy 模板引擎** 提供模板引擎支持。
5. **集成 JFinal Active Record** 提供数据库操作支持。
6. **支持常见 Web 组件:** 包括拦截器、WebSocket、处理器和控制器。

### 口号

简洁、易用、开发快、运行快。

### 宗旨

去繁求简，返璞归真，轻装上阵，高效开发。

## 优缺点

### 优势

1. **无 Servlet:** 基于 Java AIO 重写网络连接，支持异步、非阻塞和高性能。
2. **多协议支持:** 一个端口同时支持 UDP、TCP、HTTP 和 WebSocket 协议。
3. **支持嵌入式设备:** Tio-Boot 可以在 Android 系统上运行。
4. **启动速度快，体积小:** 仅提供 HTTP 服务时，打包后的 JAR 文件仅为 3MB，启动速度仅需 300ms。
5. **开发环境支持热重载:** 配合 `hotswap-classloader` 使用，可以在 20ms 内完成重载，修改代码后无需重启即可测试，大大提高开发效率。
6. **支持编译成二进制文件:** 可以使用 GraalVM 将 JAR 包编译成二进制文件。

### 资源优化

1. **内存减少一半**
2. **服务器数量减少一半**

### T-IO 性能测试数据

1. **性能测试一:** 1.9G 内存稳定支持 30 万 TCP 长连接。[详情](https://www.tiocloud.com/61)
2. **性能测试二:** 使用 T-IO 实现每秒 1051 万条聊天消息。[详情](https://www.tiocloud.com/41)
3. **性能测试三:** Netty 和 T-IO 对比测试结果。[详情](https://www.tiocloud.com/154)
4. **性能测试四:** Netty 和 T-IO Http 对比测试结果。[详情](https://tio-boot.cn/zh/performance/05.html)

### 缺点

1. **学习难度高:** 需要深厚的编程基础才能理解相关概念。

Tio-Boot 为开发者提供了高性能和高效的开发工具。然而，由于其复杂的概念和较高的学习门槛，开发者需要具备深厚的编程基础才能充分利用这个框架的优势。

## 快速开始

当前源码沿用 `nexus.io:tio-boot:2.1.9`。若本地同版本 JAR 缺少新接口，请用 JDK 8 依次安装当前 `java-model` 和本仓库源码。可用 [nexus-bom](https://github.com/io-nexus/nexus-bom) 统一管理版本。

在 `pom.xml` 中添加以下内容：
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

### 示例代码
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

启动后访问 `GET /health`。需要完整工程时，可用 [tio-boot-generator](https://github.com/io-nexus/tio-boot-generator) 生成 JDK 21 工程。

### SSE 与 WebSocket（2.1.9）

非分块 SSE 使用 `SseEmitter.openSse` 和 `sendSse`，发送返回 `false` 时应停止生产数据。用 `WsMessageRouter` 按消息类型分发，跨实例转发可选用 [tio-boot-websocket-redis](https://github.com/io-nexus/tio-boot-extensions)。`PublicHttpUrls` 提供 HTTP(S) 地址与解析结果检查，重定向目标也需重新检查。

## 常见问题解答

如果在使用过程中遇到问题，可以通过以下联系方式联系我。

## 贡献指南

欢迎 Fork 并提交 PR。

## 许可证

[MIT License](LICENSE)

## 联系方式

- 微信: jdk131219
- 邮箱: litongjava@qq.com
