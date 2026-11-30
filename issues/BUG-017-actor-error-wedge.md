---
id: BUG-017
title: "Keep an actor usable after an Error and log it"
category: bug
severity: medium
status: fixed
labels: [actor-model, resilience, errors]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:233"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:210"
created: 2026-11-30
---

## Description

`process()` catches only `Exception`. If behavior throws an `Error`, `scheduled` remains true and no future message is ever scheduled; the error also bypasses the runtime's actor/message logging. The actor silently stops processing while its mailbox grows.

## Reproduction

`ErrorWedgeRepro`: the first message throws `AssertionError`; a second message leaves `version=0` and `mailbox=1`. Harness under `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-correct\`.

## Expected

Any `Throwable` is logged with actor/message context and the cell resets its scheduling state so the next message runs (or the runtime fails the node deliberately).

## Actual

The cell wedges and the error is unlogged.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:233` — catches only `Exception`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:210` — scheduling flag is not reset on `Error`.

## Acceptance Criteria

- [ ] An `AssertionError` on one message is logged with actor/message id, and a subsequent message advances the version.
- [ ] No uncaught exception escapes the actor task.
- [ ] Full suite passes.

## Fix

The actor loop catches `Throwable` (not only `Exception`), logs actor/message/sender with the throwable, still advances the version, and continues with the next queued message.

Test: `ActorErrorTest.anErrorDoesNotWedgeTheActor`. Verification: `.\mvnw.cmd test` (72 tests, 0 failures).
