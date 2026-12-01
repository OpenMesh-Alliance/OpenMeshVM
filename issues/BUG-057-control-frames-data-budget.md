---
id: BUG-057
title: "Keep control frames admissible when the data byte budget is full"
category: bug
severity: high
status: fixed
labels: [transport, qos, flush, correctness]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:657"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:42"
created: 2026-12-01
---

## Description

The outbound byte budget added by SEC-021 used one 64 MiB total for data and control and checked it before choosing the queue. A tell/state-sync backlog therefore rejects acknowledgements and replies even though control is drained first and has room: a dropped `FlushReply` fails a durable flush, dropped acks fail moves and flushes, and the drop log blames the control queue.

## Reproduction

With the data budget full (a non-reading peer and 17 × 4 MiB tells), `send(TellAck)` is dropped although the control queue is empty.

## Expected

Control frames have their own byte budget and are not rejected because of retained data bytes.

## Actual

A single shared budget rejects them.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:657` — combined budget checked before queue selection.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:42` — one 64 MiB limit.

## Acceptance Criteria

- [x] Data and control have separate retained-byte budgets; a full data budget does not reject an ack or reply.
- [x] A regression fills the data budget and asserts the ack is accepted.
- [x] The project's build and test suite pass.

## Fix

`MAX_DATA_BYTES` (48 MiB) and `MAX_CONTROL_BYTES` (16 MiB) are tracked separately per peer; liveness is exempt. `TcpTransport.send` returns whether the frame was accepted, and the drop log names the class that was actually full.

Test: `ControlSurvivesDataBacklogTest.anAckIsAcceptedWhileTheDataBudgetIsFull`. Verification: `.\mvnw.cmd test`.
