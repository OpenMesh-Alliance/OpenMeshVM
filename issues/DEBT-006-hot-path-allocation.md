---
id: DEBT-006
title: "Reduce per-message allocation and cancel completed timer tasks"
category: debt
severity: low
status: fixed
labels: [performance, allocation, timers]
files:
  - "src/main/java/org/openmesh/vm/transport/Codec.java:46"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:166"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:303"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:794"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:328"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:770"
created: 2026-11-30
---

## Description

The message path allocates a `ByteArrayOutputStream`/`DataOutputStream` per encode and the same input pair per decode, copies payloads on `Message` construction and every `payload()` read, and allocates a new frame array per inbound message. Separately, flush/move timeout tasks stay queued after success. New actors also zero their already-zeroed off-heap block twice.

## Reproduction

Static finding: inspect the cited hot path. Allocation counts can be measured with a profiler or JFR.

## Expected

Encoding/decoding reuses buffers or writes directly to the frame, the codec path avoids defensive payload clones, completed timer tasks are cancelled, and a new block is zeroed once.

## Actual

Per frame: two stream objects, one output array copy, one inbound array, at least two payload clones; one queued timer task per successful flush/move; double zeroing per new cell.

## Evidence

- `src/main/java/org/openmesh/vm/transport/Codec.java:46` — per-encode streams.
- `src/main/java/org/openmesh/vm/transport/Codec.java:166` — per-decode streams.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:303` — per-frame array.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:794` — flush timeout task never cancelled.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:328` — move timeout task never cancelled.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:770` — `state.clear()` re-zeroes a freshly zeroed block.

## Acceptance Criteria

- [ ] The codec avoids per-frame `ByteArray*Stream` allocation and redundant payload clones without changing the wire format.
- [ ] Successful flush/move cancels its timeout `ScheduledFuture`.
- [ ] A new cell zeroes its block once.
- [ ] Full suite passes.

## Fix

Encoding and decoding reuse thread-local `ByteArrayOutputStream`/`DataInputStream` pairs, the mailbox codec uses `Message.payloadDirect()` instead of cloning, successful flush/move cancels its scheduled timeout (`ScheduledFuture` stored on the waiter/context), and a new cell no longer clears a block that the allocator already zeroed. The wire format is unchanged.

Verification: `.\mvnw.cmd test` (59 tests, 0 failures), including the full codec round-trip suite.
