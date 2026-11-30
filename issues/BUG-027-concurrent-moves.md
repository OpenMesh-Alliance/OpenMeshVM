---
id: BUG-027
title: "Serialize moves per actor and reject concurrent attempts"
category: bug
severity: critical
status: fixed
labels: [migration, split-brain, concurrency]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:490"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:498"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:516"
created: 2026-11-30
---

## Description

`initiateMove` froze/drained the actor and then `moves.put(actor, context)` without an in-flight guard. A second move overwrote the first context, used the same epoch, and both targets could install a copy; one caller hung and mailbox messages were lost.

## Reproduction

Two concurrent moves to b and c: one caller succeeds, the other times out; both targets hold an epoch-2 cell with divergent values (16/101) or a dropped mailbox.

## Expected

Exactly one move per actor; a concurrent attempt fails without touching the actor.

## Actual

Context overwrite and duplicate owners.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:490` — epoch computed.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:498` — unconditional `put`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:516` — remove by key.

## Acceptance Criteria

- [ ] `moves.putIfAbsent` before freezing; a second attempt fails with a specific error.
- [ ] One successful move leaves exactly one live copy and one owner.
- [ ] Regression test covers two concurrent moves.
- [ ] Full suite passes.

## Fix

`initiateMove` registers the context with `putIfAbsent` before freezing; the second caller is rejected. All failure paths and `failMove` remove the exact context. `ConcurrentMoveTest` races two moves and asserts one success and one live copy.

Verification: `.\mvnw.cmd test` (78 tests, 0 failures).
