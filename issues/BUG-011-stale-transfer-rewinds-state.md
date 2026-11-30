---
id: BUG-011
title: "Reject stale or duplicate transfers by epoch"
category: bug
severity: high
status: fixed
labels: [migration, data-loss, epoch]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:819"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:847"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:853"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:868"
created: 2026-11-30
---

## Description

`onTransfer` installs a transferred cell and disposes the previous one without comparing the transfer epoch with the current placement/cell epoch. A delayed or replayed `TRANSFER` from an earlier move therefore replaces a newer live actor with old state and discards the newer mailbox. `onTransferAck` likewise matches by actor id only, so a late ack can complete a newer move.

## Reproduction

A live actor at value 5/version 1 receives an equal-epoch `Transfer` carrying value 0. Observed: value becomes 0 while placement remains epoch 1. Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-correct\StaleTransferRepro.java`.

## Expected

A transfer is accepted only if its epoch is newer than the effective placement/current cell; an equal or lower epoch is ignored. A transfer ack completes only the matching target and new epoch.

## Actual

The cell is replaced unconditionally and the placement is left at the existing epoch; late acks complete newer moves by actor id.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:819` — `onTransfer` lacks an epoch check.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:847` — replaces the cell.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:853` — placement keeps the existing epoch.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:868` — `onTransferAck` ignores `ack.epoch()`.

## Acceptance Criteria

- [ ] A transfer with epoch <= the current effective epoch does not change the cell, mailbox, or placement.
- [ ] `TRANSFER_ACK` must match the move target and the registered new epoch.
- [ ] A replayed/duplicate-transfer test leaves the newer state at value 5.
- [ ] Full suite passes.

## Fix

`onTransfer` now rejects a transfer whose epoch is not strictly newer than both the directory placement and any existing local cell, before allocating or replacing anything. Combined with the SEC-004 ack correlation, a late transfer ack can no longer complete a newer move.

Test: `StaleTransferTest.aTransferAtTheCurrentEpochCannotRewindState`. Verification: `.\mvnw.cmd test` (64 tests, 0 failures).
