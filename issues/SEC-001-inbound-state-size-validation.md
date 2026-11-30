---
id: SEC-001
title: "Validate inbound state size before replacing or promoting an actor"
category: bug
severity: critical
status: fixed
labels: [security, data-loss, migration, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:577"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:585"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:518"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:711"
created: 2026-11-30
---

## Description

Inbound actor state is copied without checking it against the node's fixed off-heap capacity. An oversized `TRANSFER` removes and disposes the existing actor *before* the copy fails, and an oversized `STATE_SYNC` is stored as a replica that can never be promoted. The result is destroyed state, a wedged actor id, a leaked block, and a failure-detection loop that aborts.

## Reproduction

1. Start a node with the default 1024-byte state capacity and an actor `victim`.
2. Open a raw TCP connection, send `HELLO`, then `Transfer(victim, epoch=2, state=new byte[4096])` (or `StateSync` with 4096 bytes and a foreign owner).
3. Query `victim`, try to re-create it, and trigger `markDead` for the foreign owner.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-sec\TransferRepro.java` and `PromoteRepro2.java`, run with `java --class-path <repo>/target/classes`.

## Expected

The node rejects state larger than its local block before touching the existing actor, keeps the actor queryable, and promotes other replicas even if one is invalid.

## Actual

Observed from the harness:

```
failed to handle Transfer[...]: IllegalArgumentException: state of 4096 bytes exceeds capacity 1024
after query failed: IllegalStateException: actor is not on this node: victim
placement after: Optional[Placement[actor=victim, nodeId=a, epoch=1, ...]]
re-create failed: IllegalStateException: actor already exists: victim
markDead threw: java.lang.IllegalArgumentException: state of 4096 bytes exceeds capacity 1024
after failed promotion: replicas contains ghost=true, cells contains ghost=false
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:577` — removes the existing cell.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:580` — disposes its off-heap block.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:585` — only now validates via `restoreState`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:518` — `STATE_SYNC` stores the state without a capacity check.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:711` — promotion copies state outside the guarded allocation `try/catch`.
- `src/main/java/org/openmesh/vm/memory/OffHeapBlock.java:109` — the only capacity check, too late for the destructive path.

## Acceptance Criteria

- [ ] An oversized `TRANSFER` is rejected before `cells.remove`/`dispose`; the existing actor remains queryable and the id can be served or re-created, with no off-heap leak.
- [ ] An oversized `STATE_SYNC` creates no replica entry; a failed promotion is isolated per replica and does not abort later promotions or the heartbeat tick.
- [ ] Regression tests cover both paths and the full suite passes.

## Fix

Inbound `TRANSFER` and `STATE_SYNC` state is now checked against `allocator.blockSize()` before any destructive action. A transfer builds and restores the new cell first, swaps it in, and disposes the old cell only afterwards; failures dispose the partial cell and leave the old actor serving. Promotion validates replica size and isolates each replica behind a `try/catch`, so one bad replica cannot abort the loop or the heartbeat tick.

Tests: `InboundStateValidationTest.oversizedTransferLeavesTheExistingActorIntact`, `oversizedSyncCreatesNoReplicaOrPlacement`. Verification: `.\mvnw.cmd test` (34 tests, 0 failures).
