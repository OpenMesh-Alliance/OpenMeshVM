---
id: PERF-003
title: "Pace tell retries and keep heartbeats ahead of the data backlog"
category: debt
severity: high
status: fixed
labels: [performance, delivery, failure-detection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:578"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:588"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:607"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:453"
created: 2026-11-30
---

## Description

Every pending cross-node tell is re-sent on every 200 ms retry tick with no per-message backoff, no pending-set bound, and no in-flight budget. With 20,000 pending 1 KiB tells the outbound queue (4096) stays full, `TELL` retries crowd out heartbeats on the same per-peer FIFO, and the peer marks the node dead while it is alive. The run showed ~416k dropped frames in 4 s and 20 MB of payload cloned per tick.

## Reproduction

`RetryAmplificationProbe`: a sink peer heartbeats but never acks tells, reads at 10 frames/s; send 20,000 1 KiB tells. `pendingTells=20000`, `droppedFrames=415786`, heartbeats stop reaching the peer.

## Expected

Pending tells are bounded, retries use per-message backoff and a bounded in-flight rate, heartbeats bypass the data backlog, and drop logging is rate-limited. The peer keeps receiving heartbeats while retries are pending.

## Actual

Full-table resend every 200 ms; unbounded pending set; heartbeats share one FIFO and are starved.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:578` — pending tells added without bound.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:588` — full-table scan per tick.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:607` — resend with no backoff/in-flight cap.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:453` — one 4096-frame FIFO for all frames.

## Acceptance Criteria

- [ ] Pending tells are capped by `Builder.maxPendingTells`; overflow is dropped with a rate-limited `WARN`.
- [ ] Retries use per-message exponential backoff (capped) instead of a full resend every tick.
- [ ] Heartbeats/LEAVE use a priority path ahead of the data queue; the peer receives heartbeats during a retry storm.
- [ ] Drop logging is rate-limited.
- [ ] Full suite passes.

## Fix

Pending tells are capped by `Builder.maxPendingTells` (default 10,000) with a drop+`WARN`; each tell carries a `nextAttempt` and attempt count and retries with exponential backoff (200 ms doubling, capped at 1 s) instead of every tick. Heartbeats and `LEAVE` use a separate 256-frame priority queue that the writer drains before the data queue, and outbound-full warnings are rate-limited to one per second per peer.

Test: `PendingTellBoundTest.pendingTellsAreBounded`. Verification: `.\mvnw.cmd test` (74 tests, 0 failures).
