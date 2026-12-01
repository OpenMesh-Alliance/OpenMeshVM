---
id: DEBT-020
title: "Remove unused transport and actor members left by earlier refactors"
category: debt
severity: low
status: fixed
labels: [dead-code, cleanup]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:159"
  - "src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:20"
  - "src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:46"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:330"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:466"
created: 2026-12-01
---

## Description

`sendAndAwait` and its `done`-future plumbing, the single-argument `SerialExecutor` constructor plus `execute`, no-arg `freezeAndDrain`, and `ActorCell.state()` have no callers in main or tests.

## Expected

Unused members are removed or exercised.

## Actual

Maintenance-only paths enlarge the internal surface and invite accidental use.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:159` — unused `sendAndAwait`.
- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:20` — unused constructor.
- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:46` — unused `execute`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:330` — unused no-arg overload.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:466` — unused `state()`.

## Acceptance Criteria

- [x] No production or test caller remains for the listed members.
- [x] The members and unused plumbing are removed; the suite stays green.

## Fix

Removed `TcpTransport.sendAndAwait` and the `OutboundFrame.done` future plumbing, the one-argument `SerialExecutor` constructor plus `Executor.execute`, no-arg `ActorCell.freezeAndDrain`, and `ActorCell.state()`.

Verification: `.\mvnw.cmd test` (112 tests, 0 failures).

## Fix (2026-12-01, final scan)

Removed the write-only lastSentStateVersion/lastSentMailboxVersion/mailboxSent fields, their getters, and their assignments in markSyncSent.

