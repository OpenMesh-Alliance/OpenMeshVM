---
id: BUG-016
title: "Flush LEAVE before closing the transport"
category: bug
severity: medium
status: fixed
labels: [shutdown, failure-detection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:414"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:116"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:375"
created: 2026-11-30
---

## Description

`close()` enqueues `LEAVE` on the asynchronous outbound queue and immediately closes the transport, which stops each writer and clears its queue. The `LEAVE` is usually discarded, so peers wait for the failure timeout instead of marking the node dead immediately, contradicting spec §2.6.

## Reproduction

`GracefulLeaveRepro`: in 4/5 runs the peer still reported `isAlive("a")` immediately after `a.close()` and only marked it dead after ~1.05 s. Harness under `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-correct\`.

## Expected

`close()` waits for the `LEAVE` frame to be written (bounded) before stopping writers and closing sessions. Peers mark the node dead well below `failureTimeout`.

## Actual

The queued frame is cleared by `OutboundQueue.stop()`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:414` — `sendBroadcast(Leave)` then `transport.close()`.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:116` — `close()` stops outbound queues.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:375` — `stop()` interrupts and clears the queue.

## Acceptance Criteria

- [ ] A two-node test calls `close()` and observes `isAlive(other)` false within a small bound (e.g. <300 ms), well below `failureTimeout`.
- [ ] Shutdown remains bounded if the peer is unreachable.
- [ ] Full suite passes.

## Fix

Outbound frames now carry an optional completion future; `TcpTransport.awaitOutbound` waits until queues are empty and no writer is mid-write. `OpenMeshNode.close()` sends `LEAVE` and waits up to 300 ms for delivery before stopping writers and closing sessions.

Test: `GracefulLeaveTest.aGracefulCloseIsVisibleBeforeTheFailureTimeout`. Verification: `.\mvnw.cmd test` (71 tests, 0 failures).
