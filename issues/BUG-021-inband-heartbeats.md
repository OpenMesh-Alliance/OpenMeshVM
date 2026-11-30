---
id: BUG-021
title: "Keep liveness traffic from queuing behind bulk frames"
category: bug
severity: critical
status: fixed
labels: [failure-detection, split-brain, transport]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:352"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:401"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:697"
created: 2026-11-30
---

## Description

Inbound heartbeats share the TCP stream with `TELL`/`STATE_SYNC`/`TRANSFER`. `readFrame` cannot return until the full declared frame has arrived, so a 4 MiB frame at 16 Mbit/s delays the heartbeat behind it for ~2 s — longer than the 1.5 s failure timeout. The receiver promotes the replica while the owner is alive; because death is permanent, the cluster does not heal.

## Reproduction

`InboundSlowFrame`: seed a durable replica on B from A, send one valid 4 MiB `TELL` at ~2 MiB/s with a heartbeat queued behind it. Observed `alive=false`, promotion to B epoch 2, while A is alive.

## Expected

Liveness traffic is not ordered behind bulk frames in either direction (separate control channel, frame interleaving, or a timeout derived from worst-case framing). No false promotion.

## Actual

One in-order reader per peer; heartbeat waits for the bulk frame; timeout marks the peer dead.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:352` — one reader per peer.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:401` — full-frame read.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:697` — timeout from last processed heartbeat.

## Acceptance Criteria

- [ ] A throttled 4 MiB frame does not cause `isAlive=false` or promotion.
- [ ] Liveness has a path that cannot be blocked by bulk replication/migration frames.
- [ ] Regression test covers both directions.
- [ ] Full suite passes.

## Fix

The transport now reports read progress for every received chunk; the node treats that as liveness. A large frame arriving slowly therefore keeps the peer alive instead of letting the heartbeat timer expire.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
