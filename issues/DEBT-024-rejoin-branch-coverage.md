---
id: DEBT-024
title: "Exercise the dead/left re-admission branches in regression tests"
category: debt
severity: high
status: fixed
labels: [tests, membership, rejoin, regression]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:970"
  - "src/test/java/org/openmesh/vm/runtime/RejoinNeverContactedTest.java:26"
  - "src/test/java/org/openmesh/vm/runtime/GracefulLeaveTest.java:12"
created: 2026-12-01
---

## Description

The re-admission and `left` tombstone branches are not reached by the current regression tests.
`RejoinNeverContactedTest` waits past the failure timeout, but a never-contacted peer has no
`lastSeen` and is never added to `dead`, so the `dead.contains(peer)` branch is not entered.
`GracefulLeaveTest` never sends a post-`LEAVE` heartbeat, so the tombstone branch is not entered.
A regression in re-admission could silently recreate BUG-028 while the suite stays green.

## Reproduction

1. Run `RejoinNeverContactedTest` with a breakpoint/log in the `dead.contains(peer)` branch; it is
   never hit (`deadPeers=0`).
2. Send `HELLO`, then `LEAVE` before any heartbeat, reconnect, and send a newer heartbeat; the
   peer stays dead because the `left && previous == null` predicate is not covered.

## Expected

Tests first establish a real dead/left peer, then verify re-admission and directory bootstrap,
including the LEAVE-before-first-heartbeat + newer-incarnation case.

## Actual

The tests assert `!isAlive` in states that never exercised the branches.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:970` — re-admission branch.
- `src/test/java/org/openmesh/vm/runtime/RejoinNeverContactedTest.java:26` — never-contacted wait.
- `src/test/java/org/openmesh/vm/runtime/GracefulLeaveTest.java:12` — no post-LEAVE heartbeat.

## Acceptance Criteria

- [ ] A test establishes `deadPeers()==1` and then verifies re-admission.
- [ ] The LEAVE-before-first-heartbeat + newer-incarnation case is covered and resolved.
- [ ] The project's build and test suite pass.

## Fix

Added `RejoinTest`: one test establishes a real dead peer (`deadPeers()==1`) and verifies
re-admission plus directory bootstrap; the other sends `LEAVE` before the first heartbeat and
then a newer-incarnation heartbeat, exercising the tombstone branch. Both branches already behaved
correctly after BUG-038; the gap was coverage.

Verification: `.\mvnw.cmd test` → 126 tests, 0 failures.
