---
id: PERF-006
title: "Stop re-sending the whole drain backlog on every replication tick"
category: debt
severity: high
status: open
labels: [replication, performance, design]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:678"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:427"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:264"
created: 2026-11-30
---

## Description

`mailboxVersion` advances on every dequeue, so `hasUnsyncedMailbox()` stays true for an entire drain and `sendSync` includes the whole remaining mailbox on every 50 ms tick. `snapshot()` also copies the mailbox before `includeMailbox` is even decided.

## Reproduction

8,192 queued 1 KiB messages, ~1 ms handler: every 50 ms a full ~8 MB mailbox snapshot is copied and encoded for ~8 s; `snapshot()` costs ~65 KB vs 112 B for `stateView()`.

## Expected

Replication work per tick is bounded/delta-based; the mailbox copy happens only when included.

## Actual

O(backlog) copy + wire every tick; outbound queue overflows, dirty never clears (BUG-024 retry), loop amplifies.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:678` — snapshot before include decision.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:427` — mailbox list copy.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:264` — version bump on dequeue.

## Acceptance Criteria

- [ ] Replication sends only the delta (or a capped slice) while a backlog drains.
- [ ] The mailbox is not copied when not included.
- [ ] A 10k-backlog probe shows bounded per-tick work and no queue drop storm.
- [ ] Full suite passes.

## Fix

<!-- Filled in the same commit as the fix. -->
