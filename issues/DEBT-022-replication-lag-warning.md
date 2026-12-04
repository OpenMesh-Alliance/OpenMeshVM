---
id: DEBT-022
title: "Warn when replication lag opens the data-loss window"
category: debt
severity: medium
status: fixed
labels: [observability, replication, failover]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:731"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:407"
created: 2026-12-01
---

## Description

Replication lag is computed only inside `health()` and surfaced only by the CLI `STATUS` command.
The replicator tick and ack path never warn when actors are lagging or a mailbox stays unsynced, so
the documented "writes after the last snapshot are lost" window can be wide without any signal.

## Reproduction

1. Make a replica slow or unreachable.
2. Keep writing to an actor.
3. Observe no WARN/ERROR from the owner; only `health()`/`STATUS` shows the lag.

## Expected

A periodic check emits a WARN (or metric) when lagging actors or the oldest unsynced mailbox
exceeds a threshold.

## Actual

No log or metric outside the pull-only health snapshot.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:731` — replicator tick.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:407` — lag only in health.
- `README.md:141` — documented loss window.

## Acceptance Criteria

- [ ] A threshold breach emits a bounded WARN/metric.
- [ ] A test induces lag and asserts the warning fires once per threshold window.
- [ ] The project's build and test suite pass.

## Fix

The heartbeat tick now checks lagging actors and unsynced mailboxes and emits a WARN at most
once per five seconds, with counts and the first actor id. Added `ReplicationLagWarningTest` with
a fake replica that never acknowledges a sync.

Verification: `.\mvnw.cmd test` → 127 tests, 0 failures.
