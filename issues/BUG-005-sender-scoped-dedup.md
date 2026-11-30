---
id: BUG-005
title: "Scope message deduplication by sender"
category: bug
severity: high
status: fixed
labels: [delivery, at-least-once, message-loss]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:67"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:513"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:185"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:870"
created: 2026-11-30
---

## Description

The receiver deduplicates tells by message id alone, but message ids are generated per node from a 20-bit random seed. `onTell` receives the sender id and discards it. Two senders can produce the same id for the same actor; the second message is acknowledged and never enqueued, silently violating the documented at-least-once contract.

## Reproduction

1. Start one receiving node and two sender nodes.
2. Deliver two `Tell` frames for the same actor with the same `messageId` but different `from` nodes and different payloads.
3. Observe the second payload is acknowledged (`TELL_ACK`) but never processed.

The IDs are generated at `OpenMeshNode.java:67`; the sender is available at `onTell(String from, ...)` but not passed into the dedup key at `:513`.

## Expected

Deduplication keys include the sender (or ids are cluster-unique), so distinct messages from different senders are both processed. Duplicate retries from the same sender remain idempotent.

## Actual

`ActorCell.offer` maintains one `LinkedHashSet<Long>` per actor and treats an id collision as a duplicate regardless of sender.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:67` — ids seeded from `nextLong(1 << 20)`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:513` — constructs `Message(tell.messageId(), ...)`, dropping `from`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:185` — dedup check uses only `message.id()`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:870` — pending-tell key is also `actor#id` without sender.
- `docs/specs/SPEC-openmesh-vm.md:71` — promises at-least-once delivery.

## Acceptance Criteria

- [ ] Dedup identity includes the sender (or message ids are proven cluster-unique).
- [ ] A test delivers the same id from two senders to one actor and asserts both are processed.
- [ ] Retries from one sender remain deduplicated.
- [ ] Full suite passes.

## Fix

`Message` now carries the sender node id, deduplication keys on `sender#id`, and the mailbox wire codec serializes the sender alongside the id and payload. Retries from one sender remain idempotent; distinct messages from different senders can share a numeric id without one being dropped.

Test: `SenderScopedDedupTest.theSameIdFromTwoSendersIsProcessedTwice`. Verification: `.\mvnw.cmd test` (39 tests, 0 failures).
