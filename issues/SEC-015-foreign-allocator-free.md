---
id: SEC-015
title: "Reject freeing an off-heap block through a different allocator"
category: bug
severity: low
status: fixed
labels: [memory, isolation, allocator]
files:
  - "src/main/java/org/openmesh/vm/memory/OffHeapAllocator.java:62"
  - "src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:16"
created: 2026-12-01
---

## Description

`OffHeapAllocator.free` checks capacity but not block ownership. A block from allocator A can be freed through allocator B, then B can hand the same memory to another actor while A still considers it allocated.

## Reproduction

`ForeignFree`:

```
sameBlock=true
firstAllocated=1
secondAllocated=0
valueSeenBySecond=0
```

## Expected

`free` rejects a block whose owner is not this allocator.

## Actual

A foreign allocator can recycle live memory.

## Evidence

- `src/main/java/org/openmesh/vm/memory/OffHeapAllocator.java:62` — only capacity is checked.
- `src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:16` — owner is stored but unused.

## Acceptance Criteria

- [x] Freeing through the wrong allocator throws and leaves ownership unchanged.
- [x] A regression test covers the foreign-free case.

## Fix

`OffHeapAllocator.free` now compares the block's owner with `this` before marking it freed or returning it to the free list.

Test: `OffHeapAllocatorOwnershipTest.aForeignAllocatorCannotFreeTheBlock`. Verification: `.\mvnw.cmd test` (112 tests, 0 failures).
