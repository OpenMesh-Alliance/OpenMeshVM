---
id: SEC-006
title: "Apply resource limits to every ingress path"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, limits]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:819"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:853"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:642"
  - "src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:24"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:52"
  - "src/main/java/org/openmesh/vm/runtime/ReplicaData.java:11"
created: 2026-11-30
---

## Description

Several previously added bounds do not cover all ingress paths: `TRANSFER` can create unlimited cells/directory entries even with `maxDirectoryEntries` set, the per-peer inbound queue is unbounded, and mailbox limits are count-only while payloads can be 16 MiB. A peer can therefore bypass the configured limits or exhaust heap through large messages.

## Reproduction

- `maxDirectoryEntries(5)`: send 50 `TRANSFER` frames for distinct actors; observe `cells=50 directory=50`.
- One peer sends 200 queries plus large tells behind a slow actor; observe hundreds of queued decoded frames retained.
- 29 messages of ~2 MiB fill a live mailbox to ~60 MB with `maxMailboxSize=10000`.

Harnesses: `TransferFloodRepro.java`, `InboundQueueRepro.java`, `ReplicaMailboxRepro.java` under `C:\Users\maxbo\AppData\Local\Temp\opencode\om-security-r2\`.

## Expected

Every path that creates a cell, queues a frame, or retains a mailbox enforces the same configured count and byte budgets, rejects before allocating, and reports the rejection.

## Actual

`TRANSFER` bypasses `maxDirectoryEntries`; `SerialExecutor` has no bound; mailboxes bound message count only and replicas retain the same unbounded byte volume.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:819` — `onTransfer` has no directory/actor cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:853` — installs and acks without a limit check.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:642` — submits to an unbounded per-peer queue.
- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:24` — `tasks.addLast` without a bound.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:52` — count-only mailbox check.
- `src/main/java/org/openmesh/vm/runtime/ReplicaData.java:11` — retains the whole mailbox.

## Acceptance Criteria

- [ ] `TRANSFER` respects `maxDirectoryEntries`/local-actor and mailbox/state byte budgets before allocating or acking.
- [ ] Per-peer inbound queues are bounded by count/bytes and reject or close on overflow.
- [ ] Live and replica mailboxes enforce per-message and total-byte budgets in addition to message count.
- [ ] Regression tests cover transfer flood, inbound burst, and large-message mailbox.
- [ ] Full suite passes.

## Fix

`TRANSFER` now refuses to create a local cell/directory entry when either reaches `maxDirectoryEntries`. Per-peer inbound queues are bounded by `Builder.maxInboundQueue` and drop+log on overflow. Actor mailboxes enforce both `maxMailboxSize` (count) and `maxMailboxBytes` (per-message and total payload bytes), with bytes tracked on enqueue, dequeue, drain, and restore; replica snapshots with a mailbox over the byte budget are rejected without an ack.

Tests: `ResourceLimitTest.transferRespectsTheDirectoryLimit`, `mailboxRejectsBeyondTheByteBudget`. Verification: `.\mvnw.cmd test` (70 tests, 0 failures).

## Regression (2026-12-01, round 2)

The inbound-queue fix bounded task count only. `SerialExecutor` still retains decoded frames with no byte budget: a queued `STATE_SYNC`/`TRANSFER` can retain up to 16 MiB, and `maxInboundQueue` is 4,096 per queue (two queues per peer).

- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:28` - only `tasks.size()` is checked.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:971` - submits decoded messages without a size.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2324` - count default 4,096.

Acceptance: per-peer queues enforce a configurable retained-byte budget in addition to the task count; a unit test proves the byte budget rejects and recovers.

## Fix (2026-12-01, round 2)

`SerialExecutor` now tracks the retained bytes of queued frames and refuses a submission that would exceed `maxInboundQueueBytes` (new builder option, default 64 MiB) in addition to the task count. `OpenMeshNode` passes an estimate for tells, state syncs, transfers, and mailbox pushes; a dropped frame releases its barrier slot as before.

Test: `SerialExecutorByteBoundTest.theByteBudgetRejectsAndThenRecovers` (a 60-byte task runs; 50 fits; 60 more is rejected; the budget frees after the drain). `ResourceLimitTest` stays green. Verification: `.\mvnw.cmd test`.

## Regression (2026-12-01, final scan)

The byte budget is only as good as the estimate. `inboundRetainedBytes` charged `QueryReply`/`MoveReply`/`FlushReply` 128 bytes, omitted `StateSync.ownerNode`/`type` and `Transfer.type`, and under-counted a `QueryReply` carrying a full state. An 8 MiB `QueryReply` was charged 128 bytes, so a backed-up queue could retain far more than `maxInboundQueueBytes`.

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:779` - default case 128 bytes.
- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:44` - trusts the estimate.

## Fix (2026-12-01, final scan)

`org.openmesh.vm.transport.WireSize.estimate` counts every attacker-controlled field (state, mailbox payloads and sender bytes, actor/owner/type/error strings); both the inbound queue estimate and the new outbound byte budget use it. `WireSizeTest` asserts a 1 MiB state plus a 1,000-character owner is counted for `StateSync`, and a `QueryReply`'s state counts.

Verification: `.\mvnw.cmd test`.
