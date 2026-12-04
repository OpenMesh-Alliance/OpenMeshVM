---
id: PERF-023
title: "Platform thread per connection pin a stack per remote socket"
loop: production-readiness
category: debt
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServerConfig.java:100", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:168"]
owner_action: false
created: 2026-12-01
---

## Description

`ThreadMode.PLATFORM` is the default and `TcpTransport` adopts it without override, so the default
1,024 concurrent inbound sockets pin 1,024 OS threads (~1 MB reserved stack each on x64). Before this
branch the accept loop used virtual threads.

## Why It Matters

A cheap connection flood becomes ~1 GB of native footprint reachable by an unauthenticated peer. The
design itself notes VIRTUAL is safe for a single whole-connection handler; the adoption does not opt
in, and no test exercises the virtual branch.

## Detection / Reproduction

`SocketServerConfig.java:100`, `SocketServer.java:123-128`, `TcpTransport.java:166-172`. Open 1,024
idle connections; `jcmd Thread.print` shows 1,024 `openmesh-socket-conn-*` platform threads.

## Expected

The adoption states and verifies its per-connection thread budget.

## Actual

Platform threads by default, never exercised as virtual.

## Acceptance Criteria

- [x] Either the transport selects a mode and the choice is documented with its stack cost, or the cap reflects it.
- [x] A test covers the selected mode.
- [x] Full suite green.

## Fix

`TcpTransport` now selects `ThreadMode.VIRTUAL` explicitly and documents why: one blocked socket per
connection thread makes a platform stack per peer the wrong default, while a virtual thread keeps the
per-socket cost small. Both socket-library modes are covered by `ThreadModeTest`.

Tests: `ThreadModeTest.virtualModeRunsTheHandlerOnAVirtualThread`,
`ThreadModeTest.platformModeRunsTheHandlerOnAPlatformThread`.

Verification: `.\mvnw.cmd -B test` -> 383 tests, 0 failures.