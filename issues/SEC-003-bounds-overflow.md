---
id: SEC-003
title: "Make the off-heap bounds check overflow-safe"
category: bug
severity: low
status: fixed
labels: [security, memory-safety, bounds-check]
files:
  - "src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:156"
  - "src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:83"
  - "src/main/java/org/openmesh/vm/api/ActorState.java:57"
  - "docs/specs/SPEC-openmesh-vm.md:30"
created: 2026-11-30
---

## Description

`checkRange` adds `offset + length` in `int` arithmetic. A pair such as `offset = 1, length = Integer.MAX_VALUE` overflows to a negative number, passes the check, and `readBytes` attempts a multi-gigabyte allocation. This contradicts the documented bounds-checked state view and turns a programming error into an `OutOfMemoryError`.

## Reproduction

```java
var state = new ActorState(new OffHeapAllocator().allocate());
state.readBytes(1, Integer.MAX_VALUE);
```

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\prl\BoundsRepro.java`, run with `-Xmx64m`.

## Expected

`IndexOutOfBoundsException` before any allocation.

## Actual

```
thrown=java.lang.OutOfMemoryError msg=Requested array size exceeds VM limit
```

## Evidence

- `src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:156` — `offset + length > capacity` can overflow.
- `src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:83` — allocates `new byte[length]` after the faulty check.
- `src/main/java/org/openmesh/vm/api/ActorState.java:57` — exposes the unchecked path publicly.
- `docs/specs/SPEC-openmesh-vm.md:30` — promises bounds-checked access.

## Acceptance Criteria

- [ ] `checkRange` rejects any offset/length pair whose sum would overflow.
- [ ] `readBytes(1, Integer.MAX_VALUE)` throws `IndexOutOfBoundsException`, not `OutOfMemoryError`.
- [ ] A regression test covers overflow, negative values, and valid boundary access.
- [ ] Full suite passes.

## Fix

`checkRange` now compares against `capacity - offset` instead of computing `offset + length`, so an overflowing sum cannot pass. The exception message uses a `long` sum for diagnostics.

Test: `ActorStateTest.rejectsRangesThatWouldOverflowInt` covers `readBytes(1, Integer.MAX_VALUE)` and `readBytes(Integer.MAX_VALUE, 1)`. Verification: `.\mvnw.cmd test` (58 tests, 0 failures).
