---
id: BUG-080
title: "maxConnections is global, but documented per acceptor"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:117", "src/main/java/org/openmesh/vm/socket/SocketServerConfig.java:8"]
owner_action: false
created: 2026-12-01
---

## Description

`tryReserve(config.maxConnections())` uses one server-wide counter, while the design (§7.5) and the
config javadoc state "per acceptor, so the server-wide cap is `acceptors x maxConnections`". With
`acceptors(4)` the real cap is 1,024, not 4,096.

## Why It Matters

An embedder raising `acceptors` for throughput silently rejects at a quarter of the documented
capacity, which looks like a capacity bug in production. No test configures more than one acceptor.

## Detection / Reproduction

`SocketServer.java:117`; `acceptors(2).maxConnections(1)` admits one concurrent connection, not two.

## Expected

Either the cap is per acceptor as documented, or the docs and javadoc say server-wide.

## Actual

The code is global; the docs and the config javadoc are per-acceptor.

## Acceptance Criteria

- [x] Code and docs agree, one way or the other.
- [x] Test: `acceptors(2).maxConnections(1)` admits 2, or the doc states the global cap.
- [x] Full suite green.

## Fix

The docs were the wrong side: acceptors share one listener, so a per-acceptor counter could reject a
connection while another acceptor has a free slot. Design 7.5, the config javadoc and the builder
example now state the server-wide cap the code has always enforced.

Test: `ConnectionLimitTest.maxConnectionsIsServerWideAcrossAcceptors` (acceptors(2) with
maxConnections(1) admits exactly one connection).

Verification: `.\mvnw.cmd -B test` -> 365 tests, 0 failures.