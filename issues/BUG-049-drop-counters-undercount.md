---
id: BUG-049
title: "Report every dropped message path in health and STATUS"
category: bug
severity: medium
status: fixed
labels: [observability, health, backpressure]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:458"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:86"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:867"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:260"
created: 2026-12-01
---

## Description

`NodeHealth.droppedFrames` is populated only from `transport.droppedFrames()`, which counts
outbound queue-full/write failures. Inbound queue drops, control-queue drops, pending-tell limit
drops, unknown-actor drops, and mailbox rejects are log-only. An operator sees `dropped=0` while
the node sheds traffic.

## Reproduction

1. Configure a small mailbox (`maxMailboxSize=50`).
2. Send 500 tells to one actor.
3. `MailboxBoundTest` shows about 450 rejects, while `health().droppedFrames()` stays 0.

## Expected

Health and `STATUS` expose distinct counters for inbound, control-queue, mailbox, pending-tell,
and unknown-actor drops.

## Actual

Only outbound transport drops are counted.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:458` — health uses transport counter.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:86` — outbound-only definition.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:867` — log-only inbound drop.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:260` — log-only mailbox reject.

## Acceptance Criteria

- [ ] Each drop path increments its own counter, visible in health/`STATUS`.
- [ ] A mailbox-bound test asserts the mailbox-drop counter increases.
- [ ] The project's build and test suite pass.

## Fix

`NodeHealth` now exposes `droppedInbound`, `droppedControl`, `droppedMailbox`,
`droppedPendingTells`, and `droppedUnknownActor`; each drop path increments its counter and
`STATUS` prints all of them. `MailboxBoundTest` asserts the mailbox counter.

Verification: `.\mvnw.cmd test` → 122 tests, 0 failures.
