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
