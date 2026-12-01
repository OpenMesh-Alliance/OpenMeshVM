---
id: BUG-060
title: "Wake the outbound writer when a control or liveness frame is queued"
category: bug
severity: high
status: fixed
labels: [transport, failure-detection, latency]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:666"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:634"
created: 2026-12-01
---

## Description

After the three-queue change, the writer could park on `queue.poll(200 ms)` while priority/control queues were empty; enqueueing a later liveness or control frame did not wake it. Heartbeats were therefore delivered in bursts at the data-poll timeout (~5/s regardless of configuration), and a query/flush reply on an idle link gained ~170–200 ms. With valid timing configs such as heartbeat 50 ms / failureTimeout 150 ms, healthy peers were repeatedly marked dead, triggering promotion/repair churn.

## Reproduction

Heartbeats sent every 50 ms arrive in bursts of ~4 per 200 ms; a pair with 50/150 ms flaps (29 dead/alive transitions in 3 s).

## Expected

A liveness or control frame enqueued on an idle writer is written within a few milliseconds.

## Actual

It waits for the data poll timeout.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:666` — the only blocking poll was on the data queue.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:634` — enqueue never signalled the writer.

## Acceptance Criteria

- [x] A control frame sent after the writer has parked is written within ~100 ms.
- [x] Heartbeats at 50 ms cadence are delivered at that cadence.
- [x] The project's build and test suite pass.

## Fix

`enqueue` notifies a per-peer signal monitor after queueing; the writer drains priority, control, and data non-blocking and waits on the signal when all three are empty (re-checking inside the lock to avoid lost wakeups), preserving drain order.

Tests: `OutboundWakeupTest.aLivenessFrameDoesNotWaitForTheDataPollTimeout`, `OutboundWakeupTest.theControlQueueIsAlsoWokenPromptly`. Verification: `.\mvnw.cmd test`.
