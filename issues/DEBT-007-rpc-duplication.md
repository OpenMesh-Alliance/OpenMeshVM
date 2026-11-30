---
id: DEBT-007
title: "Remove duplicated request/reply boilerplate and the unused directory flag"
category: debt
severity: low
status: fixed
labels: [duplication, simplification]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:184"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:214"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:249"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:880"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:24"
created: 2026-11-30
---

## Description

`queryState`, `flush`, and remote `move` repeat the same request-id / future / send / await / cleanup cycle, and `awaitReply`/`awaitDone` are identical apart from the generic type. `Directory.apply` also allocates an `AtomicBoolean` change flag that no caller reads, with no unit test for the convergence rule.

## Reproduction

n/a — static finding.

## Expected

One private request/await helper serves all RPC paths, with unchanged exception messages; the directory convergence rule is expressed without an unused flag and tested directly.

## Actual

Three copies of the RPC skeleton; two duplicate wait helpers; unused `AtomicBoolean` in `Directory.apply`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:184` — query request cycle.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:214` — flush request cycle.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:249` — move request cycle.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:880` — duplicate await helpers.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:24` — unused change flag.

## Acceptance Criteria

- [ ] One request/await helper is used by all RPC paths with unchanged error messages.
- [ ] The unused directory flag is removed or used.
- [ ] `DirectoryTest` covers higher epoch, equal-epoch tie, and no-change.
- [ ] Full suite passes.

## Fix

`queryState`, `flush`, and remote `move` now share one `exchange(...)` helper for request id, future registration, send, await, and cleanup. `Directory.apply` no longer computes an unused change flag; it returns `void`, and `DirectoryTest` asserts the resulting placement instead of a return value.

Verification: `.\mvnw.cmd test` (59 tests, 0 failures).
