---
name: tio-boot-local-install
description: 本地安装 tio-boot 2.1.9 时 Maven 拒绝 JDK 21，并在非交互环境卡在 GPG 签名。
---

## Symptom
默认 JDK 21 下执行 `mvn install` 失败，`require-jdk8-build` 规则提示必须用 JDK 8 构建。改用 JDK 8 后又在 `maven-gpg-plugin:sign` 处失败，报 `gpg: signing failed: Operation cancelled`。

## Cause
根 pom 的 enforcer 规则限定 `[1.8,1.9)`；发布用的 GPG 插件绑定在 install 阶段，非交互终端无法提供签名口令。

## Fix
用 JDK 8 构建并跳过签名：`JAVA_HOME=<jdk8> mvn install -DskipTests -Dgpg.skip=true`。依赖方仍用 JDK 21 编译。

## Verification
2026-12-12 安装成功并输出 `BUILD SUCCESS`，本机仓库中 `nexus/io/tio-boot/2.1.9`、`tio-websocket-common`、`tio-websocket-server` 的构件更新为新构建。随后聊天服务用 JDK 21 离线重打成功，fat jar 中的 `WebsocketServerConfig` 已包含 `maxMessageSize`。
