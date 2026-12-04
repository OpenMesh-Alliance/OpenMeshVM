---
id: SEC-032
title: "One unauthenticated host can occupy the whole inbound table"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:168", "src/main/java/org/openmesh/vm/socket/SocketServer.java:117"]
owner_action: false
created: 2026-12-01
---

## Description

Admission control is one global count. There is no per-source limit and no accept-rate limit, and the
membership allowlist is checked only after the socket has taken a slot. A single host can hold all
1,024 slots with idle or pre-handshake sockets.

## Why It Matters

Legitimate peers are then rejected immediately (`retryCount` 0), heartbeats fail, and the failure
detector marks every member dead — a trivial remote denial of service on cluster membership and a
source of replica-promotion churn.

## Detection / Reproduction

`TcpTransport.java:168`, `SocketServer.java:117`. Open 1,024 idle sockets from one host, then connect
as a configured peer.

## Expected

Excess sockets from one source are rejected without consuming member capacity.

## Actual

A single source exhausts the table.

## Acceptance Criteria

- [x] An inbound cap per remote address (or a documented global cost budget) exists.
- [x] Test: a peer still handshakes while one source holds `maxConnections - 1` sockets.
- [x] Full suite green.

## Fix

`SocketServerConfig` adds `maxConnectionsPerSource` (default 64). `ConnectionRegistry` keeps a
per-address reservation count and refuses a reservation when that source is at its cap, atomically
with the global cap; admission and the drain accounting carry the source address through.

Tests: `ConnectionRegistryTest.oneSourceCannotConsumeEverySlot`,
`ConnectionLimitTest.oneSourceCannotTakeEverySlot`.

Verification: `.\mvnw.cmd -B test` -> 371 tests, 0 failures.