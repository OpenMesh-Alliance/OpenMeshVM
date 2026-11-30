---
id: PERF-002
title: "Bound mailboxes and stop full-mailbox replication every tick"
category: debt
severity: high
status: fixed
labels: [performance, memory, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:51"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:179"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:435"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:506"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:286"
created: 2026-11-30
---

## Description

The actor mailbox is an unbounded `ArrayDeque`, and `onTell` acknowledges immediately after enqueueing. A slow behavior or sustained producer grows the heap without limit until OOM. Because replication sends the entire pending mailbox plus full state every 50 ms, an N-message backlog also costs O(N) copies and O(N) wire messages on every tick.

## Reproduction

1. Send 200,000 tells to an actor whose handler sleeps 1 ms per message.
2. Read `queryState(actor).mailboxSize()`.

Harness: probe in `C:\Users\maxbo\AppData\Local\Temp\opencode\perf-probe\`.

## Expected

A configured mailbox bound provides backpressure or a documented rejection signal, and per-tick replication work is bounded (delta or cap) rather than proportional to the whole backlog.

## Actual

Observed:

```
told=200000 enqueueMs=20 mailboxSize=199985
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:51` — unbounded `ArrayDeque`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:179` — `offer` always enqueues; only `closed` is checked.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:506` — `TELL_ACK` is sent immediately after enqueue.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:435` — every replication tick sends a full snapshot.
- `src/main/java/org/openmesh/vm/transport/Codec.java:286` — serializes every mailbox message, cloning payloads.

## Acceptance Criteria

- [ ] `offer` enforces a configured bound and reports rejection/backpressure; a slow-actor burst test keeps `mailboxSize <= bound`.
- [ ] Per-tick replication work is bounded and a 10k-message backlog does not trigger a full resend every 50 ms.
- [ ] The wire format and documented delivery semantics remain consistent.
- [ ] Full suite passes.

## Fix

Mailboxes now have a configurable bound (`Builder.maxMailboxSize`, default 10,000). `offer` rejects beyond the bound; remote senders get no `TELL_ACK` and retry, local tells are rejected with a rate-limited `WARN`. Each cell tracks a mailbox version, and `STATE_SYNC` carries `mailboxIncluded` plus that version: replication only sends the mailbox when it changed since the last enqueue, so an idle backlog is not re-serialized every tick. The state snapshot remains bounded by the fixed state capacity.

Tests: `MailboxBoundTest.theMailboxNeverExceedsItsConfiguredBound`, updated `CodecTest` for the new sync fields. Verification: `.\mvnw.cmd test` (41 tests, 0 failures).
