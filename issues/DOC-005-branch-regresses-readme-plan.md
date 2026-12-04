---
id: DOC-005
title: "Active branch regresses main's corrected README and verification-log text"
loop: open-source-readiness
category: docs
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["README.md:98", "tasks/plan.md:100"]
owner_action: false
created: 2026-12-01
---

## Description

`origin/main` carries the corrected replication wording and a current verification
entry. The `feature/crdt-store` branch, which is 67 commits ahead, contains the
older text instead: the README says a replication tick "discards the replica's
flushed mailbox" (the behavior BUG-036 removed), and the plan log ends with
"the current suite count is in the latest verification entry below" with no entry
below it. Merging the branch would revert both fixes.

## Why It Matters for Open Source

The README is the only place embedders learn when a post-flush message survives
failover, and the plan log is the project's evidence standard. Both would become
wrong on the public default branch the moment this branch merges.

## Detection / Reproduction

1. `git show origin/main:README.md | Select-String 'Continuous replication'` shows "is state-only".
2. `git show HEAD:README.md | Select-String 'Continuous replication'` shows "which discards the replica's flushed mailbox".
3. `git show origin/main:tasks/plan.md | Select-String 'Latest verification'` shows the 89-test entry; `git show HEAD:tasks/plan.md` ends with the dangling "entry below" sentence.

## Expected

The branch keeps `main`'s corrected README paragraph and verification entry, and
the README agrees with `docs/specs/SPEC-openmesh-vm.md:141` and the
`mailboxDepth() != 0` guard in `OpenMeshNode.java:956`.

## Actual

The branch's versions are older than the ones already merged to `main`.

## Evidence

- `README.md:98` (HEAD) - "Continuous replication sends the new state with an empty mailbox, which discards the replica's flushed mailbox".
- `docs/specs/SPEC-openmesh-vm.md:141` - "Continuous replication is skipped while the mailbox is non-empty, so it cannot erase a flushed mailbox".
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:956` - `if (!cell.isDirty() || cell.mailboxDepth() != 0) { ... continue; }`.
- `tasks/plan.md:95,100` (HEAD) - "32 tests" and a dangling "latest verification entry below".
- `git rev-list --left-right --count origin/main...HEAD` returns `0 67`, so the branch is not behind; it re-applied older text.

## Acceptance Criteria

- [ ] README's durability paragraph matches SPEC section 2.3/3.1 and the mailbox guard.
- [ ] `tasks/plan.md` ends with a dated entry naming the commit, command, and current suite result; no dangling "entry below".
- [ ] `git diff origin/main HEAD -- README.md tasks/plan.md` contains no reverted correction.
- [ ] The build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
