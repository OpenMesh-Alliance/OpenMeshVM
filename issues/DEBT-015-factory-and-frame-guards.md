---
id: DEBT-015
title: "Free blocks on factory failure and guard frame/mailbox allocation"
category: debt
severity: medium
status: fixed
labels: [memory, protocol, hardening]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1493"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:208"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:353"
created: 2026-11-30
---

## Description

A throwing actor factory leaked the already-allocated off-heap block. `Codec` never checked the encoded frame size, and `readMailbox` pre-sized a list to an unbounded count before reading entries.

## Reproduction

200 throwing `createActor` calls leaked 200 blocks; an 18-byte mailbox frame with count 1,000,000 allocated ~4 MB; an oversized message encoded past the 16 MiB cap and killed the session.

## Expected

Factory failure frees the block; encoding enforces `MAX_BYTES`; mailbox count is bounded by the remaining payload.

## Actual

Leaks and oversized frames.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1493` — `newCell` factory call.
- `src/main/java/org/openmesh/vm/transport/Codec.java:208` — encode return.
- `src/main/java/org/openmesh/vm/transport/Codec.java:353` — mailbox count.

## Acceptance Criteria

- [ ] A throwing factory returns its block to the allocator.
- [ ] Encoding a frame over `MAX_BYTES` throws `ProtocolException`.
- [ ] A mailbox count larger than `available/16` is rejected before allocation.
- [ ] Full suite passes.

## Fix

`newCell` frees the block when the factory throws or returns null; `Codec.encode` checks the final length; `Codec.readMailbox` bounds the count by the remaining payload.

Tests: `FactoryLeakTest`, `CodecTest.rejectsMailboxCountBeyondTheRemainingPayload`. Verification: `.\mvnw.cmd test` (84 tests, 0 failures).

## Regression (2026-12-01, round 2)

The codec guard from the original fix landed, but an oversized `tell` is still accepted into the retry loop, and the outbound writer treats the local `ProtocolException` from encoding as a session failure. One 17 MiB tell closes the peer session on every retry (observed 7 times in 5 s) and discards unrelated queued frames.

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:275` - `tell` does not validate the payload.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:665` - any runtime exception closes the session.

## Fix (2026-12-01, round 2)

`tell` computes the resulting `TELL` frame size and rejects a payload that cannot fit with `IllegalArgumentException` before creating a pending tell. `TcpTransport` handles `ProtocolException` (a local encode failure) by dropping only that frame and keeping the session; I/O failures still close it.

Test: `OversizedTellTest` (payload rejection and "the next frame is still delivered with the session intact"). Specification §2.5 documents the rejection.

Verification: `.\mvnw.cmd test`.
