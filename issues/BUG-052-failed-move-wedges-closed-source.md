---
id: BUG-052
title: "Recover a source cell that was closed before a late-mailbox push failed"
category: bug
severity: high
status: open
labels: [migration, mailbox, race, liveness]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1506"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:626"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:460"
created: 2026-12-01
---

## Description

`onTransferAck` takes a mailbox view and, if it looks empty, calls `closeAndDrain()` on the
source cell. A tell can arrive between the view and the close, so `closeAndDrain()` returns it and
the code queues a late `MAILBOX_PUSH`. If the push then times out or the target dies, `failMove`
tries to restore and unfreeze the cell, but both methods return immediately when `closed` is true.
The cell stays in `cells`, frozen and closed, while the directory still names this node as owner.

## Reproduction

1. Move an actor whose mailbox is momentarily empty.
2. Let a tell arrive between `mailboxView()` and `closeAndDrain()`.
3. Kill the target or let the late push expire.
4. The move fails, but the source cell never processes another tell and still owns the placement.

## Expected

A failed move after the late-mailbox handoff restores the source cell (or removes it and repairs
the placement); a subsequent tell is processed and the source owns the actor again.

## Actual

`restoreMailbox`/`unfreezeAndSchedule` are no-ops on a closed cell; the actor is wedged.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1506` — close-and-drain path.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:626` — `failMove` recovery.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:460` — restore/unfreeze skip closed.
- Residual of BUG-033/BUG-041.

## Acceptance Criteria

- [ ] No move path closes the source cell before the handoff is committed, or `failMove` removes
  and republishes a closed source.
- [ ] A move whose late push fails leaves a source that processes a subsequent tell.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
