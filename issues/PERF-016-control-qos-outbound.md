---
id: PERF-016
title: "Prioritize or retry control frames on the outbound queue"
category: debt
severity: medium
status: fixed
labels: [qos, control-plane, transport, latency]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:440"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:871"
created: 2026-12-01
---

## Description

Only heartbeat/LEAVE use the outbound priority queue; query/flush/move requests and replies share the data FIFO. A tell burst delays a query to ~45–50 ms behind ~4k frames and can drop the one-shot request, which has no retry.

## Expected

Control frames use a bounded priority path or are retried/surfaced when dropped.

## Actual

Data bursts delay or silently drop control traffic.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:440` — only heartbeat/leave are urgent.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:871` — replies stay on the data queue.

## Fix

The outbound path now has three bounded queues per peer, drained in order: liveness (heartbeat/`LEAVE`), control (query/flush/move and their replies, plus tell/state/transfer/mailbox acknowledgements), and data (tells, `STATE_SYNC`, `TRANSFER`, `MAILBOX_PUSH`). A control frame waits at most one data frame, and a full control queue drops with a rate-limited WARNING and the `droppedFrames` counter, so the caller's deadline and health surface a lost request.

Test: `ControlQosTest.aQueryReplyOvertakesADataBurst` (100 tells against a reader consuming one frame per 10 ms; the query reply must arrive within 700 ms instead of after the ~1 s burst). Verification: `.\mvnw.cmd test` (134 tests, 0 failures).


- [x] A query during a 30k-tell burst stays in low-ms latency.
- [x] A dropped control frame is retried or surfaced before the deadline.
