---
id: SEC-017
title: "Bound and account for mailbox sender metadata"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, mailbox]
files:
  - "src/main/java/org/openmesh/vm/api/Message.java:20"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:300"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1098"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:328"
created: 2026-12-01
---

## Description

`Message.sender` is decoded with no length limit and is not counted toward `maxMailboxBytes`. A single message can retain up to ~16 MiB of sender metadata in a live mailbox or replica, and the sender is later logged in full on actor failure.

## Reproduction

`SenderBound` sends one state-sync message with a 1,000,000-character sender and an empty payload to a node with `maxMailboxBytes(1024)`: `heldReplicas=1`, `retainedSenderChars=1000000`.

## Expected

Sender ids are bounded at decode and their bytes count toward mailbox budgets.

## Actual

Sender metadata bypasses the byte cap.

## Evidence

- `src/main/java/org/openmesh/vm/api/Message.java:20` — no sender bound.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:300` — payload-only accounting.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1098` — payload-only replica accounting.
- `src/main/java/org/openmesh/vm/transport/Codec.java:328` — 16 MiB string limit.

## Acceptance Criteria

- [x] Sender ids are capped at decode and in `Message`.
- [x] Sender bytes count toward live/replica mailbox budgets.
- [x] Oversized sender is rejected before storage and not logged in full.

## Fix

`Message` caps the sender at 128 characters and precomputes its UTF-8 size; `Codec.readMailbox` reads the sender with that bound and rejects an oversized one before allocating a `Message`. Mailbox accounting in `ActorCell` (offer, full check, drain, restore), replica sync validation, and the pending-tell byte budget now use `Message.retainedBytes()` (payload plus sender metadata). The actor-failure log already prints the bounded sender.

Tests: `SenderMetadataBoundTest` (constructor cap, 1,000,000-character sender rejected at decode, 40-byte sender + 30-byte payload rejected by a 64-byte mailbox budget). Verification: `.\mvnw.cmd test` (124 tests, 0 failures).
