---
id: PERF-012
title: "Avoid UTF-8 byte allocations when sizing STATE_SYNC frames"
category: debt
severity: low
status: fixed
labels: [allocation, replication, hot-path]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:706"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:753"
created: 2026-12-01
---

## Description

`stateSyncSize` measures string lengths with `String.getBytes(UTF_8).length`. Every replication tick allocates arrays for actor id, owner id, and type; a full sync adds one per mailbox sender, before the codec encodes the same strings again.

## Expected

Measure UTF-8 length without allocating, or cache lengths on the actor/placement.

## Actual

The exact-size guard adds avoidable garbage and encoding CPU to the replication hot path.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:706` — `utf8Length` allocates a byte array.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:753` — called on every `sendSync`.

## Acceptance Criteria

- [x] `stateSyncSize` performs no `byte[]` allocation for string lengths.
- [x] The exact-size test still passes.

## Fix

`utf8Length` walks code points and computes the encoded length without allocating. The exact-size test now includes multi-byte owner/type strings.

Test: `StateSyncSizeTest.theSizeEstimateMatchesTheEncodedFrameExactly`. Verification: `.\mvnw.cmd test` (111 tests, 0 failures).
