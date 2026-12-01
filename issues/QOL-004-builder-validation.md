---
id: QOL-004
title: "Validate builder peer and actor-type configuration"
category: qol
severity: low
status: fixed
labels: [configuration, builder, validation]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1857"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1863"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:152"
created: 2026-12-01
---

## Description

`Builder.peer` accepts blank ids, self ids, invalid ports, and silently overwrites duplicate ids. `Builder.actorType` accepts null and fails later with a raw NPE, unlike `registerActorType`.

## Expected

Configuration errors fail fast with `IllegalArgumentException`, matching `registerActorType`.

## Actual

A self peer is accepted and reported alive; a null factory produces an NPE.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1857` — peer accepts any id/host/port.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1863` — actor type accepts null.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:152` — stricter `registerActorType`.

## Acceptance Criteria

- [x] The builder rejects self/blank/duplicate peer ids and invalid ports.
- [x] Null actor types and factories are rejected with a clear message.
- [x] Tests cover the rejection paths.

## Fix

`Builder.peer` validates id, host, port, self-peering, and duplicates. `Builder.actorType` validates type length and rejects a null factory with `IllegalArgumentException`.

Test: `BuilderValidationTest.peerConfigurationFailsFast` and `actorTypeConfigurationFailsFast`. Verification: `.\mvnw.cmd test` (115 tests, 0 failures).
