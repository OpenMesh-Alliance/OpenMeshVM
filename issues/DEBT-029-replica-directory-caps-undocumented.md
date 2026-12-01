---
id: DEBT-029
title: "Document the replica and directory caps that can silently disable replication"
category: debt
severity: medium
status: fixed
labels: [docs, resource-limits, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2075"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2076"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1155"
  - "README.md:18"
created: 2026-12-01
---

## Description

`maxReplicas` defaults to 10,000 and `maxDirectoryEntries` to 100,000. When the replica cap is
reached, new snapshots are rejected with a log warning, actors stay unreplicated, and `flush`
times out. Neither default nor the rejection behavior is documented in the README/spec, while the
project promises every actor is replicated. `maxReplicas` also lacks Javadoc.

## Reproduction

`n/a — static finding`.

## Expected

Both defaults and the rejection behavior are documented; `maxReplicas` has Javadoc; a test covers
the documented limit (or the cap is derived from the directory cap).

## Actual

The caps are invisible to operators and the public API docs.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2075` — default replica cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2076` — directory cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1155` — rejection path.
- `README.md:18` — "every actor is replicated" promise.

## Acceptance Criteria

- [ ] Defaults, valid ranges, and rejection behavior are documented.
- [ ] `maxReplicas` has accurate Javadoc.
- [ ] A test exercises the documented limit.
- [ ] The project's build and test suite pass.

## Fix

Documented both defaults and the rejection behavior in README and SPEC §11, and added Javadoc to
`maxReplicas`. The directory-cap behavior is covered by
`ResourceLimitTest.createActorRespectsTheDirectoryLimit`; the replica cap is exercised by the
existing `ResourceLimitTest` replica-limit case.

Verification: `.\mvnw.cmd test` → 124 tests, 0 failures.
