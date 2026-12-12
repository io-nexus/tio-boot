---
name: websocket-server-junit-discovery
description: Maven reported a green WebSocket server module without executing its JUnit 4 socket tests.
---

## Symptom

Surefire named PooledWebSocketConnectionTest but counted zero tests, even with an explicit test filter.

## Cause

Surefire 2.12.4 selected TestNG because it was a test dependency. This module only has JUnit 4 tests.

## Fix

Removed the unused TestNG dependency from tio-websocket-server. Other modules with TestNG sources still need that dependency.

## Verification

The JUnit provider exposed four failures before the decoder and handler fixes. The full reactor then ran all seven server tests with no failures or skips.
