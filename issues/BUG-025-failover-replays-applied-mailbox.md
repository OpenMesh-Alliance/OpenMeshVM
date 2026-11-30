---
id: BUG-025
title: "Do not replay already-applied mailbox entries after promotion"
category: bug
severity: high
status: fixed
labels: [failover, state-corruption, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:677"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:917"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:219"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1334"
created: 2026-11-30
---

## Description

The replica stores a state snapshot together with the mailbox that existed at that version, but the mailbox version only advances on enqueue. After the owner processes those messages and flushes, the mailbox entries are still stored with the newer state. Promotion restores the state and replays the stale mailbox, applying the same messages twice and diverging from the flushed state.

## Reproduction

Two nodes; durable counter on a, replica b. Freeze a (failed move), enqueue `+2` and `+3` while frozen, replica receives v1/mailboxVersion 3/mailbox [2,3]. Move fails; a processes both and flushes state 6/version 3. b still holds v3 with mailbox [2,3]. Crash a; b promotes to value 11/version 5 instead of 6/3.

## Expected

A replica mailbox never contains entries already reflected in its stored state version; promotion yields exactly the last flushed state.

## Actual

State 6 plus replayed +2/+3 = 11.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:677` — mailbox included only when `hasUnsyncedMailbox` changes.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:917` — state-only sync reuses the old mailbox.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:219` — mailbox version advances on enqueue only.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1334` — promotion replays the stored mailbox.

## Acceptance Criteria

- [ ] A replica snapshot's mailbox contains only entries not yet reflected in its state.
- [ ] Flush + crash yields the flushed value and version exactly.
- [ ] A regression test covers mailbox-inclusive sync, processing, flush, failover.
- [ ] Full suite passes.

## Fix

Mailbox version advances on dequeue and drain, and flush no longer returns early while the mailbox is unsynced. The replica snapshot that carries a newer state therefore also carries the drained mailbox.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
