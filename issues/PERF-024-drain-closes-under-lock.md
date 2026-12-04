---
id: PERF-024
title: "Drain closes sockets while holding the registry monitor"
loop: production-readiness
category: debt
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java:64"]
owner_action: false
created: 2026-12-01
---

## Description

`closeAll` iterates the live set and calls `connection.closeAs(...)` — a syscall plus teardown —
inside `synchronized (lock)`. The same monitor is needed by `tryReserve`, `release`, `add`, and
`remove`.

## Why It Matters

During a drain the acceptor blocks in `tryReserve` for the whole close loop, and every finishing
connection thread stacks on the same monitor exactly when slots are freeing. Teardown becomes a
global stall.

## Detection / Reproduction

`ConnectionRegistry.java:64-69`. Fill the registry with 1,024 connections and call `stop`; `jstack`
shows the acceptor parked in `tryReserve`.

## Expected

No socket I/O under the lock.

## Actual

Up to `maxConnections` closes happen under the lock.

## Acceptance Criteria

- [x] Connections are snapshotted under the lock and closed outside it.
- [x] Full suite green.

## Fix

`ConnectionRegistry.closeAll` snapshots the live set under the lock and closes each socket outside it,
so admission and every finishing connection thread no longer wait behind the close loop.

Verification: `.\mvnw.cmd -B test` -> 376 tests, 0 failures (behavior characterized by `DrainTest`).