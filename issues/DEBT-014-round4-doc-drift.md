---
id: DEBT-014
title: "Align retry, local tell, flush, LEAVE, and snapshot docs with the code"
category: debt
severity: medium
status: fixed
labels: [documentation, liveness]
files:
  - "docs/specs/SPEC-openmesh-vm.md:71"
  - "docs/specs/SPEC-openmesh-vm.md:74"
  - "docs/specs/SPEC-openmesh-vm.md:73"
  - "docs/specs/SPEC-openmesh-vm.md:146"
created: 2026-11-30
---

## Description

Spec/README described fixed 200 ms retries, no local retries, flush never syncing the mailbox, LEAVE behind the serialized queue, and a single actor lock for snapshots. The code uses backoff, defers/retries local tells during moves, includes the unsynced mailbox in flush, handles LEAVE inline, and uses two locks.

## Reproduction

n/a — documentation mismatch.

## Expected

Docs match the current behavior.

## Actual

As cited.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:71` — fixed cadence.
- `docs/specs/SPEC-openmesh-vm.md:74` — local tell no retry.
- `docs/specs/SPEC-openmesh-vm.md:73` — flush mailbox.
- `docs/specs/SPEC-openmesh-vm.md:146` — liveness frames.

## Acceptance Criteria

- [ ] Docs describe backoff, deferred local tells, flush mailbox behavior, inline LEAVE, and two-lock snapshots.
- [ ] Full suite passes.

## Fix

Docs updated; `LEAVE` is now handled inline like `HEARTBEAT` (immediate liveness). Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
