---
id: SEC-007
title: "Never mark a mailbox synced when its replication frame exceeds the wire limit"
category: bug
severity: high
status: fixed
labels: [replication, durability, resource-limit]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:675"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:23"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:403"
created: 2026-11-30
---

## Description

A mailbox legal under `maxMailboxBytes` (default was 16 MiB, equal to the frame cap) plus state and headers encodes to more than `Codec.MAX_BYTES`. The receiver rejects the frame, while the owner marks the mailbox synced after enqueueing, so the loss is never retried and failover loses the mailbox.

## Reproduction

`OversizeSyncFrozen`: freeze a durable actor, enqueue a near-16 MiB message; the encoded `STATE_SYNC` is 16,947,175 bytes; the replica logs `invalid frame length`; the owner reports `ownerUnsynced=0`.

## Expected

A snapshot is only marked synced when its encoded frame fits and was enqueued; the mailbox byte budget leaves room for frame overhead.

## Actual

`markMailboxSynced` runs on enqueue success without a size check; the default budget equals the frame cap.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:675` — snapshot/mark path.
- `src/main/java/org/openmesh/vm/transport/Codec.java:23` — 16 MiB cap.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:403` — receiver rejects larger frames.

## Acceptance Criteria

- [ ] `sendSync` estimates the encoded size and refuses to send/mark an over-limit snapshot.
- [ ] `maxMailboxBytes` defaults below the frame cap and rejects values that leave no overhead.
- [ ] A near-limit mailbox is either replicated in a fitting frame or stays unsynced with a `WARN`.
- [ ] Full suite passes.

## Fix

`sendSync` sums state + mailbox bytes plus 1 KiB overhead and leaves the mailbox unsynced with a `WARN` when the result exceeds `Codec.MAX_BYTES`; `markMailboxSynced` only runs after a successful enqueue. `maxMailboxBytes` now defaults to 8 MiB and the builder rejects values within 64 KiB of the frame cap.

Verification: `.\mvnw.cmd test` (74 tests, 0 failures).
