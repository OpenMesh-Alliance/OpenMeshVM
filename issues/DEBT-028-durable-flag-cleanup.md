---
id: DEBT-028
title: "Retire the always-true durable flag and its dead branches"
category: debt
severity: medium
status: fixed
labels: [api, cleanup, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:222"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:232"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:559"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:68"
created: 2026-12-01
---

## Description

`createActor` still accepts a `durable` boolean but hard-codes `true` for the cell and placement.
The `!cell.durable()` branch in `flushLocal` and the health gates are unreachable. Callers can
believe the flag selects a non-replicated mode, and the dead branch will mislead the next
durability change.

## Reproduction

`n/a — static finding`.

## Expected

Both boolean values traverse the same code; the compatibility overload is deprecated or removed
and no `!cell.durable()` branch remains. The CLI no longer reports a distinct mode.

## Actual

The flag is ignored, the dead branch remains, and the CLI still accepts/reports it.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:222` — boolean parameter.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:232` — hard-coded true.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:559` — unreachable branch.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:68` — compatibility parsing.

## Acceptance Criteria

- [ ] No dead `!cell.durable()` branch remains; the overload is deprecated or removed.
- [ ] CLI output and docs agree that every actor is replicated.
- [ ] The project's build and test suite pass.

## Fix

Removed the unreachable `!cell.durable()` and durability gates from `flushLocal`/health; every
cell is replicated. The three-argument `createActor` overloads are now
`@Deprecated(forRemoval = true)`; the two-argument form is the primary API. The wire durability
field remains for compatibility and is always true, as documented.

Verification: `.\mvnw.cmd test` → 124 tests, 0 failures.
