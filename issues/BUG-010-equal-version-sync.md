---
id: BUG-010
title: "Only store newer replica snapshots, or document equal-version acceptance"
category: bug
severity: low
status: fixed
labels: [replication, documentation]
files:
  - "docs/specs/SPEC-openmesh-vm.md:52"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:531"
created: 2026-11-30
---

## Description

The spec says the replica stores a snapshot only if its version is newer. The implementation accepts `>=`, so an equal-version sync can replace the stored state and mailbox. Either the code or the contract is wrong; today they disagree.

## Reproduction

Send two `STATE_SYNC` frames for the same actor and version with different mailbox contents and observe the second overwrite the first.

## Expected

Either equal-version snapshots are ignored (`>`) or the spec says "newer or equal" and explains why.

## Actual

`sync.version() >= current.version()` stores equal versions.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:52` — "only if its version is newer".
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:531` — uses `>=`.

## Acceptance Criteria

- [ ] Code and spec agree on equal-version behavior.
- [ ] A test pins the chosen behavior.
- [ ] Full suite passes.

## Fix

`ReplicaData` carries the mailbox version. A replica now accepts a newer state version, or an equal state version only when the snapshot includes a strictly newer mailbox version. The spec wording was updated to match. An equal-version snapshot with an older mailbox version is ignored.

Test: `ReplicaSyncVersionTest.equalStateVersionOnlyAcceptsANewerMailboxVersion`. Verification: `.\mvnw.cmd test` (59 tests, 0 failures).
