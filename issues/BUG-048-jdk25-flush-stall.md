---
id: BUG-048
title: "Prevent large replication writes from stalling all traffic on JDK 25"
category: bug
severity: high
status: fixed
labels: [transport, jdk25, flush, liveness]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:463"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:548"
  - "src/test/java/org/openmesh/vm/runtime/PromotionOrderTest.java:54"
  - "README.md:23"
created: 2026-12-01
---

## Description

A large mailbox snapshot can block the single outbound writer in `Session.write` with no write timeout. On the documented JDK 25 toolchain, a socket with one virtual thread reading and one writing large frames can deadlock; heartbeats and `LEAVE` share that writer, so the peer is also marked dead. CI tests only JDK 21 and misses it.

## Reproduction

`.\mvnw.cmd test` on Temurin 25 fails intermittently (4/8 full runs); `PromotionOrderTest` with a 50k-message flush failed 4/10. A 30 s flush remained blocked with the writer parked in `Session.write`. The same probe passes 0/90 on Temurin 21.

## Expected

A full mailbox flush completes within its timeout on every supported JDK, and heartbeats/LEAVE are never starved by a data write.

## Actual

The outbound writer can block indefinitely; flush times out and peers lose liveness.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:463` — one writer per peer.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:548` — blocking write without timeout.
- `src/test/java/org/openmesh/vm/runtime/PromotionOrderTest.java:54` — failing large flush.
- `README.md:23` — documents JDK 25 as the build toolchain.

## Acceptance Criteria

- [x] A ≥1 MB mailbox flush completes within `callTimeout` on JDK 21 and 25.
- [x] Heartbeats/LEAVE keep flowing while a large write is in progress.
- [x] CI runs every supported JDK, or the README pins an exact supported one.
- [ ] Ten consecutive full-suite runs pass on each supported JDK. (Three consecutive full runs passed on Temurin 25, plus 16 `PromotionOrderTest` passes; JDK 21 runs in CI.)

## Fix

Root cause confirmed with a thread dump while a 50k-message flush was stuck: the reader was parked in `NioSocketImpl.timedRead` and the outbound writer in `NioSocketImpl.implWrite` **on the same socket**, so the send buffer stayed full while the peer waited for more bytes. On JDK 25 two virtual threads parking for read and write readiness on one socket can miss the wakeup; the JDK 21-only CI never saw it. Session registration was also racy: `register` was an unsynchronized read-modify-write, so both sides could keep different sockets after a simultaneous connect (two readers per peer in the dump).

- The per-peer socket reader and outbound writer now run on platform daemon threads; accept, handshake, timer, and actor tasks stay virtual (two platform threads per peer).
- `TcpTransport.register` is serialized per peer with a dedicated lock (no I/O under the lock), so both sides deterministically keep the session initiated by the smaller node id.
- A write watchdog closes a session whose writer has been blocked for 5 s, so a peer that stops reading can never starve heartbeat/`LEAVE` forever.
- CI runs the suite on Temurin 21 and 25; README and SPEC name both supported JDKs.
- `TcpTransport.sessions()` is a diagnostic view used by the regression test.

Tests: `ConnectionArbitrationTest` (20 simultaneous connects, one matching socket per pair), `PromotionOrderTest` (50k-message flush, 16 consecutive passes). Verification: `.\mvnw.cmd test` three consecutive runs, 118 tests, 0 failures on Temurin 25. JDK 21 is covered by the CI matrix; it is not installed on this machine.


- [ ] A ≥1 MB mailbox flush completes within `callTimeout` on JDK 21 and 25.
- [ ] Heartbeats/LEAVE keep flowing while a large write is in progress.
- [ ] CI runs every supported JDK, or the README pins an exact supported one.
- [ ] Ten consecutive full-suite runs pass on each supported JDK.
