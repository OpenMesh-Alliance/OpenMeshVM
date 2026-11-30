---
id: PERF-004
title: "Stop copying the mailbox for queries that only need its size"
category: debt
severity: medium
status: fixed
labels: [performance, allocation, query]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:388"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1364"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1116"
created: 2026-11-30
---

## Description

`queryState` and remote `QUERY` call `cell.snapshot()`, which copies the entire mailbox under `mailboxLock`, although both only read `mailbox().size()`. At the default 10k bound this allocates ~71 KB per query and holds the lock while copying, delaying enqueues.

## Reproduction

`QueryAllocProbe`: bytes/query grows from 248 (empty) to 71,184 (10k messages).

## Expected

Query paths copy only state bytes and read the mailbox depth from the volatile counter; allocation stays flat as the backlog grows.

## Actual

Full `ArrayList` copy per query.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:388` — `snapshot()` copies the mailbox.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1364` — local query uses only the size.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1116` — remote query uses only the size.

## Acceptance Criteria

- [ ] Queries use a state-only snapshot plus the volatile mailbox depth; no mailbox list is allocated.
- [ ] Migration/replication keep their mailbox-inclusive path.
- [ ] Allocation stays roughly flat between 0 and 10k queued messages.
- [ ] Full suite passes.

## Fix

Added `ActorCell.stateView()`: it copies only the state bytes under `stateLock` and reads the volatile mailbox depth. Both local `queryState` and remote `QUERY_REPLY` use it, so no mailbox list is allocated for a query. Migration and replication keep the mailbox-inclusive `snapshot()`.

Verification: `.\mvnw.cmd test` (74 tests, 0 failures); query behavior is covered by `LocalActorTest`, `ClusterRoutingTest`, and `HealthSnapshotTest`.
