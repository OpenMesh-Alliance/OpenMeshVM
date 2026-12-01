---
id: DEBT-025
title: "Record the single-class node design and its size boundary"
category: debt
severity: medium
status: fixed
labels: [architecture, documentation, maintainability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1"
  - "docs/specs/SPEC-openmesh-vm.md:96"
  - "tasks/plan.md:61"
created: 2026-12-01
---

## Description

`OpenMeshNode` is about 2,550 lines and holds routing, directory anti-entropy, replication, failure detection, promotion, the move protocol, flush waiters, and the builder. SPEC §3 and `tasks/plan.md` still justify the single-class design as "small enough not to justify a separate class yet" and present `Replicator`/`FailureDetector` as if they were separate components.

## Expected

The documentation states whether the single-class design is intentional, names the boundary, and either records a size limit or splits replication/failure detection into collaborators.

## Actual

The rationale is stale and the diagram implies structure that does not exist.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1` — one class for all runtime concerns.
- `docs/specs/SPEC-openmesh-vm.md:96` — component diagram lists Replicator/FailureDetector.
- `tasks/plan.md:61` — "small enough not to justify a separate class yet".

## Acceptance Criteria

- [ ] SPEC §3 and `tasks/plan.md` state the current design honestly and name a size boundary for future growth.
- [ ] No behavior change.

## Fix

## Fix

Documentation-only: SPEC §3 now states that the runtime is one class by design up to about 3,000 lines, `tasks/plan.md` uses the same boundary, the `ProtocolException` contract and Task 4 acceptance match decode-to-`Unknown`, the wire table carries numeric type bytes in order, §2.3 matches the empty-mailbox tick, and §3.2 names the platform reader/writer threads.

Verification: `.\mvnw.cmd test`; no code behavior changed.
