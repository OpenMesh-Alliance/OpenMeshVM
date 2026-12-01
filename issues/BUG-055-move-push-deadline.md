---
id: BUG-055
title: "Use the caller's move deadline for the late-mailbox push"
category: bug
severity: low
status: fixed
labels: [migration, timeout]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1669"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2422"
created: 2026-12-01
---

## Description

The move timer uses the caller's `timeout`, but `queuePush` sets the late-mailbox push deadline to `now + callTimeout`. A `move(actor, target, 30s)` on a node with a 5 s `callTimeout` fails after about 5 s while the target is still acknowledging the push, forcing a caller retry. This is the same class BUG-049 fixed for flush.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1669` — push deadline uses `callTimeout`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2422` — `MoveContext` stores no caller deadline.

## Acceptance Criteria

- [x] A move with a caller timeout longer than `callTimeout` does not fail at `callTimeout` when the target acks the transfer and the push later but within the caller's timeout.
- [x] The project's build and test suite pass.

## Fix

## Fix

`MoveContext` stores the caller's absolute deadline and `queuePush` uses it for the late-mailbox push instead of `callTimeout`. Test: `MovePushDeadlineTest.aMoveUsesTheCallersDeadlineForTheLateMailbox` (a fake target acks the transfer after 200 ms and the push after 800 ms while `callTimeout` is 300 ms; the 3 s move succeeds).

Verification: `.\mvnw.cmd test`.
