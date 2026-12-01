---
id: DEBT-032
title: "Rate-limit hot-path drop warnings"
category: debt
severity: medium
status: open
labels: [observability, logging, overload]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:702"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1023"
created: 2026-12-01
---

## Description

Unknown-actor tells and dropped control/inbound frames log one WARN per message. A burst of
undeliverable traffic becomes a log flood and synchronous console I/O on the delivery/reader
threads, amplifying the overload it reports. Other paths already rate-limit.

## Reproduction

Send 500 tells to unknown actor ids; observe 500 WARN records (two console lines each).

## Expected

Warnings are rate-limited per peer/actor/window while the drop counters keep incrementing.

## Actual

One WARN per dropped message.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:702` — unknown-actor WARN.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1023` — queue-drop WARN.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:328` — existing rate-limit pattern.

## Acceptance Criteria

- [ ] A burst produces a bounded number of warnings; counters still increment.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
