---
id: DEBT-030
title: "Report actors that are permanently lost when an orphaned placement expires"
category: debt
severity: high
status: open
labels: [observability, failover, data-loss]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:955"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1837"
  - "src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12"
created: 2026-12-01
---

## Description

`expireOrphans` removes a placement after the grace period with no log and no counter. When the
owner and its only replica are both lost, the actor disappears silently; `NodeHealth` exposes no
orphaned/lost count, so on-call cannot tell which actors were lost.

## Reproduction

`.\mvnw.cmd -B -Dtest=NoSurvivingCopyTest test` — the placement disappears after both holders are
declared dead, but no log line names the lost actor.

## Expected

A rate-limited WARN/ERROR names the actor when its orphaned placement expires without a replica,
and health/`STATUS` expose an orphaned/lost count.

## Actual

Silent removal.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:955` — expiry removal.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1837` — grace start.
- `src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12` — no loss count.

## Acceptance Criteria

- [ ] Expiry without a surviving copy logs the actor id at WARN/ERROR (rate-limited).
- [ ] Health/`STATUS` expose the lost/orphaned count; a test asserts both.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
