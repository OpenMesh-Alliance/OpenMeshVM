---
id: SEC-021
title: "Cap mailbox sender metadata and count it against the mailbox budget"
category: bug
severity: medium
status: open
labels: [security, memory, mailbox, input-validation]
files:
  - "src/main/java/org/openmesh/vm/api/Message.java:20"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:362"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:304"
created: 2026-12-01
---

## Description

Mailbox `sender` strings have no length cap and are not counted against the mailbox byte budget;
only payload bytes are. A member can send a `STATE_SYNC`/`TRANSFER`/`MAILBOX_PUSH` with a
1,000,000-character sender and an empty payload to retain large metadata outside
`maxMailboxBytes`, and a failing actor logs that sender in full.

## Reproduction

Send a replica snapshot with one message whose sender is 1,000,000 characters and empty payload to
a node with `maxMailboxBytes(1024)`; the replica is accepted and the metadata retained.

## Expected

Sender ids are capped (e.g. 128 characters) at the `Message`/codec boundary, and mailbox/replica
accounting includes UTF-8 sender bytes.

## Actual

Sender metadata is unbounded and uncounted.

## Evidence

- `src/main/java/org/openmesh/vm/api/Message.java:20` — no cap.
- `src/main/java/org/openmesh/vm/transport/Codec.java:362` — reads up to frame limit.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:304` — payload-only accounting.

## Acceptance Criteria

- [ ] An oversized sender is rejected before allocation/storage.
- [ ] Mailbox byte accounting includes sender metadata; a regression covers it.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
