---
id: BUG-024
title: "Record replication progress only after delivery, not enqueue"
category: bug
severity: high
status: fixed
labels: [durability, replication, retry]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:652"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:689"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:455"
created: 2026-11-30
---

## Description

The replicator clears `dirty` before the async send and marks the mailbox synced as soon as `send()` reports a successful enqueue. A full outbound queue or connect/write failure drops the frame without an exception, so the sync is never retried and health can report no lag. A durable actor silently stops replicating after a transient outage.

## Reproduction

`LateJoin`: write a durable actor while B is down, then start B and leave both idle. Observed `a health lag=1`, `b heldReplicas=0`, no further sync. A mailbox-only sync dropped at a full queue marks `lastSyncedMailboxVersion` and reads green.

## Expected

`dirty`/mailbox-synced are cleared only after the replica acknowledges (or the write completes and is retried on failure); drops trigger retry with backoff.

## Actual

Enqueue counts as success; drops are silent.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:652` — clears dirty before send.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:689` — marks mailbox synced on enqueue.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:455` — full queue drops.

## Acceptance Criteria

- [ ] Failed/dropped syncs leave the actor dirty/unsynced and are retried with backoff.
- [ ] Health reflects the real lag after an outage and recovers when the peer returns.
- [ ] Outage/recovery and queue-overflow tests pass.
- [ ] Full suite passes.

## Fix

Dirty/mailbox-synced flags are now cleared only on STATE_ACK; a dropped or failed sync leaves the actor dirty and the next tick retries.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
