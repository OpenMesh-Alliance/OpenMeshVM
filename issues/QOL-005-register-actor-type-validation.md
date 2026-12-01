---
id: QOL-005
title: "Validate actor types in registerActorType like the builder does"
category: qol
severity: low
status: open
labels: [api, validation, ergonomics]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:175"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2374"
created: 2026-12-01
---

## Description

`registerActorType` only null-checks and accepts blank or over-long type names, while `Builder.actorType` rejects them with `validType`. A blank type registered through the runtime method is accepted by `createActor` but every peer silently drops the placement and sync because `validType` fails there.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:175` — no length/blank validation.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2374` — builder validates.

## Acceptance Criteria

- [ ] `registerActorType` rejects null/blank/over-long types and null factories with `IllegalArgumentException`.
- [ ] `BuilderValidationTest` covers both registration paths.

## Fix
