---
id: BUG-048
title: "Enforce the directory/cell budget on local actor creation"
category: bug
severity: medium
status: fixed
labels: [resource-limits, directory, api]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:226"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2076"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1072"
created: 2026-12-01
---

## Description

`createActor` inserts a cell and a placement without checking `maxDirectoryEntries` or the local
cell count. Inbound placement/sync paths enforce the cap, so a local creator can exceed the budget
and peers drop the broadcast placement, leaving the owner with actors other nodes cannot route to.

## Reproduction

1. Build a node with `maxDirectoryEntries(0)` and start it.
2. Call `createActor("x", "counter")`.
3. `health().directoryEntries()` reports 1.

## Expected

`createActor` rejects the create when the configured budget is reached, or the API documents that
local creates are exempt.

## Actual

The local create path bypasses the limit.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:226` — create path.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2076` — default cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1072` — inbound enforcement.

## Acceptance Criteria

- [ ] `createActor` rejects at the documented directory/cell budget.
- [ ] A test configures a small cap and asserts the rejection.
- [ ] The project's build and test suite pass.

## Fix

`createActor` now rejects a create when either the directory or the local cell count has reached
`maxDirectoryEntries`. Added `ResourceLimitTest.createActorRespectsTheDirectoryLimit`.

Verification: `.\mvnw.cmd test` → 122 tests, 0 failures.
