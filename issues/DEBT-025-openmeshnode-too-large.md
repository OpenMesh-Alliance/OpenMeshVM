---
id: DEBT-025
title: "Split the failover core out of the 2,100-line OpenMeshNode"
category: debt
severity: medium
status: open
labels: [maintainability, refactor, failover]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1"
  - "tasks/plan.md:61"
created: 2026-12-01
---

## Description

`OpenMeshNode` is about 2,128 lines with roughly 45 fields. Tell/push retry, sync handling, the
move handshake, and failure repair all live in one class. The highest-risk failover logic is hard
to review in isolation, and an unrelated change can affect replication, liveness, or moves.

## Reproduction

`n/a — static finding`.

## Expected

Move and mailbox-push coordination (or replication/failure repair) live in package-private
collaborators with no behavior change.

## Actual

One class owns all of them.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1` — 2,128 lines.
- `tasks/plan.md:61` — replication/failure detection "small enough" note is stale.

## Acceptance Criteria

- [ ] At least one cohesive collaborator is extracted without behavior change.
- [ ] All existing tests pass unmodified.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
