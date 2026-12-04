---
id: CODE-001
title: "CRDT store would merge without spec, README, or runtime entry point"
loop: open-source-readiness
category: code
severity: medium
status: open
tier: 2
labels: [openmeshvm]
files: ["src/main/java/org/openmesh/vm/store/", "docs/superpowers/plans/2026-12-01-crdt-store.md:591", "README.md:1-162"]
owner_action: true
created: 2026-12-01
---

## Description

The `feature/crdt-store` branch adds 20 production classes under
`org.openmesh.vm.store` with 13 test classes, but nothing in the spec, intent, or
README mentions it and no code outside the package references it. The plan's own
"Task 22: Spec, intent, README, and final verification" is still open.

## Why It Matters for Open Source

If the branch merges first, the public repository gains a second subsystem that no
runtime path calls and no document explains. A reader will assume the store is a
supported capability, while the project's own rule says semantics are specified
first.

## Detection / Reproduction

1. `git ls-tree -r --name-only HEAD -- src/main/java/org/openmesh/vm/store` returns 20 files; `origin/main` returns 0.
2. `git grep -l 'org.openmesh.vm.store' -- 'src/main/java' ':!src/main/java/org/openmesh/vm/store'` returns nothing.
3. `git grep -in 'crdt\|keyspace' -- README.md docs/specs docs/intent` returns nothing.
4. `Select-String -Path docs/superpowers/plans/2026-12-01-crdt-store.md -Pattern 'Task 22'` shows it is still listed as a task.

## Expected

A capability lands with its spec section, intent update, README description, and
verification entry in the same merge, or does not land yet.

## Actual

The code is ahead of every public document.

## Evidence

- `src/main/java/org/openmesh/vm/store/` - `Keyspace.java`, `OrSet.java`, `PnCounter.java`, `LwwRegister.java`, and 16 more.
- `docs/superpowers/plans/2026-12-01-crdt-store.md:591` - "Task 22: Spec, intent, README, and final verification".
- `README.md` and `docs/specs/SPEC-openmesh-vm.md` - no store section.
- `umbrella/CHARTER.md:94` lists the CRDT store as current work, so the claim exists without the contract.

## Acceptance Criteria

- [ ] A store section exists in `docs/specs/SPEC-openmesh-vm.md` (or a linked spec) and the README describes the capability and its status.
- [ ] `tasks/plan.md` and `tasks/todo.md` contain the store phases and a verification entry.
- [ ] Either the store is reachable from a documented entry point, or the README marks it as not yet wired in.
- [ ] The build and test suite pass.

## Owner Action Required

Decide whether the store merges with Task 22 complete or waits on a branch. Related:
DOC-004 (agent plan in docs).

## Fix

<!-- Filled in the same commit as the fix. -->
