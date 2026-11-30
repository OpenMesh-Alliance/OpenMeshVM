---
id: DEBT-011
title: "Guard eager DEBUG log construction on the frame hot path"
category: debt
severity: low
status: fixed
labels: [performance, logging]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:684"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:667"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:777"
created: 2026-11-30
---

## Description

Every inbound frame and heartbeat builds a concatenated DEBUG message (including `getClass().getSimpleName()`) before `System.Logger` decides DEBUG is disabled (the default). This is 250–400 B of discarded garbage per frame.

## Reproduction

Static: inspect the three sites; no `isLoggable` guard exists.

## Expected

Guard the hot DEBUG sites with `LOG.isLoggable(Level.DEBUG)` so the message is built only when enabled.

## Actual

Eager string building on every frame/tick.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:684` — inbound frame debug.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:667` — heartbeat tick debug.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:777` — heartbeat receive debug.

## Acceptance Criteria

- [ ] The three hot sites check `isLoggable` before building the message.
- [ ] No change to emitted records when DEBUG is enabled.
- [ ] Full suite passes.

## Fix

The three hot sites (inbound frame, heartbeat send, heartbeat receive) now check `LOG.isLoggable(DEBUG)` before building the message, so default `INFO` logging does no per-frame string work.

Verification: `.\mvnw.cmd test` (74 tests, 0 failures).
