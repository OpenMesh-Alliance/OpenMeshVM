---
id: PERF-001
title: "Move blocking TCP sends off the timer thread and actor state lock"
category: debt
severity: high
status: fixed
labels: [performance, transport, failure-detection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:447"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:99"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:349"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:219"
  - "src/main/java/org/openmesh/vm/api/ActorContext.java:35"
created: 2026-11-30
---

## Description

`send` connects with a 2-second timeout, then writes and flushes a blocking socket with no write timeout. It is called synchronously from the single timer thread and from actor behavior while the actor's `stateLock` is held. One unreachable peer, or a peer that stops reading, stalls heartbeats, replication, failover checks, and the sending actor.

## Reproduction

1. Start a node with a peer that accepts a connection but never reads from the socket, or a peer address that black-holes connects.
2. Send messages from an actor to that peer.
3. Observe heartbeat/replication delays and `queryState`/`flush` on the sending actor blocking behind `stateLock`.

Static reproduction is sufficient: the call chain is synchronous and the socket has no write timeout (`setSoTimeout(0)` after handshake).

## Expected

Periodic work and actor execution never wait on TCP I/O. Outbound frames are queued to a writer, and behavior sends return without holding `stateLock` across a socket operation.

## Actual

`heartbeatTick`, `replicatorTick`, and `retryTells` call `send` directly on the timer thread; `ctx.send` runs inside `ActorCell.process` while `stateLock` is held.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:447` — heartbeat tick sends synchronously.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:99` — `send` ensures/connects a session with a 2 s timeout.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:349` — blocking write + flush, no write timeout.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:219` — behavior runs under `stateLock`.
- `src/main/java/org/openmesh/vm/api/ActorContext.java:35` — behavior `send` calls the runtime sender.

## Acceptance Criteria

- [ ] A peer that accepts but never reads does not delay heartbeats or `markDead` beyond `failureTimeout`.
- [ ] A behavior sending to a black-holed peer does not hold `stateLock` across I/O; concurrent `queryState`/`flush` completes within a small bound.
- [ ] Regression test with a paused/black-holed peer covers both paths.
- [ ] Full suite passes.

## Fix

`TcpTransport.send` now only validates the peer and enqueues the frame on a bounded per-peer queue (4096 frames). One virtual writer thread per peer performs connect, handshake, and write off the caller's thread; frames remain ordered per peer. Timer ticks and actor behavior therefore never wait on a socket handshake or write. A full queue drops with a `WARN` and relies on the existing retry paths (tell retry, next replication tick, move timeout).

Test: `AsyncSendTest.sendReturnsImmediatelyWhenAPeerNeverCompletesTheHandshake` measures enqueue time against a peer that accepts but never replies to `HELLO`. Verification: `.\mvnw.cmd test` (40 tests, 0 failures).
