---
id: QOL-002
title: "Fix misplaced and incomplete public API Javadoc"
category: qol
severity: low
status: fixed
labels: [docs, javadoc, public-api]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1884"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1936"
  - "src/main/java/org/openmesh/vm/api/ActorId.java:5"
created: 2026-12-01
---

## Description

The `maxReplicas` comment is attached to `maxMailboxBytes`, public `maxReplicas` has no Javadoc, and `ActorId` omits its 255-character and character-set constraints. QOL-001 claimed complete public `Builder` Javadoc.

## Expected

Each builder method documents its own behavior, and `ActorId` documents its validation rules.

## Actual

Embedders can misread `maxMailboxBytes` and discover actor-id constraints only at runtime.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1884` — replica comment on the mailbox method.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1936` — undocumented `maxReplicas`.
- `src/main/java/org/openmesh/vm/api/ActorId.java:5` — incomplete identity Javadoc.

## Acceptance Criteria

- [x] The comments attach to the correct methods.
- [x] `ActorId` states its length and character constraints.
- [x] `stateCapacity` documents its wire-limit check.

## Fix

Moved the replica Javadoc to `maxReplicas`, removed it from `maxMailboxBytes`, documented `stateCapacity`'s wire-limit validation, and added the `ActorId` length/character rules.

Verification: `.\mvnw.cmd -q -DskipTests package` succeeds (public API compiles).
