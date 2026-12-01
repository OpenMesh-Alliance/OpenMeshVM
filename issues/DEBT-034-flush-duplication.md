---
id: DEBT-034
title: "Share one flush-barrier implementation between local and remote calls"
category: debt
severity: medium
status: open
labels: [duplication, replication, flush]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:653"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1625"
created: 2026-12-01
---

## Description

`flushLocal` and `onFlushRequest` repeat the replica check, already-synced shortcut, snapshot
reservation, waiter creation/cap check, send/skip branch, and ack handling; only the reply
transport differs. A fix to reservation, cleanup, or ack semantics can land in one path and make
local and remote flush disagree about durability.

## Reproduction

`n/a — static finding`.

## Expected

One helper serves both paths with unchanged exception/reply messages.

## Actual

Two copies of the flush barrier.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:653` — local path.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1625` — remote path.

## Acceptance Criteria

- [ ] One private helper serves both paths; `ClusterRoutingTest` and `FlushSnapshotAckTest` pass.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
