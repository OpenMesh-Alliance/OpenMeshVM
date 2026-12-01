---
id: SEC-013
title: "Bound placement and replica type metadata before retaining it"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, metadata, directory]
files:
  - "src/main/java/org/openmesh/vm/transport/Codec.java:324"
  - "src/main/java/org/openmesh/vm/runtime/Placement.java:12"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1076"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1869"
created: 2026-12-01
---

## Description

Wire strings may be up to 16 MiB, and the `type` field of placements and state syncs is retained in the directory and in `ReplicaData` without a bound or allowlist check. The configured entry counts limit only the number of entries, not their metadata bytes.

## Reproduction

`MetadataBoundBypass` with `maxDirectoryEntries(2)` and `maxReplicas(2)` sends two 8 MiB type strings:

```
directoryEntries=2 heldReplicas=2
p2.type.length=8388608
p3.type.length=8388608
retainedTypeChars=16777216 configuredStateBudgetBytes=512
```

## Expected

`type` is limited to a documented maximum or must name a registered actor type before it is stored.

## Actual

A peer can retain ~16 MiB per entry outside the state budget and flood logs with multi-megabyte strings.

## Evidence

- `src/main/java/org/openmesh/vm/transport/Codec.java:324` — strings accept up to `MAX_BYTES`.
- `src/main/java/org/openmesh/vm/runtime/Placement.java:12` — no type bound.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980` — placement metadata is stored.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1076` — replica metadata is stored.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1869` — builder bounds only counts.

## Acceptance Criteria

- [x] Oversized or unknown type metadata is rejected before retention.
- [x] Retained directory/replica metadata is bounded by configured limits or an allowlist.
- [x] A regression test sends an oversized type and verifies no storage and no multi-megabyte log line.

## Fix

Placement, state-sync, and transfer types are capped at 128 characters before any directory or replica storage. Rejections log only the actor and a generic invalid-metadata warning, never the oversized string.

Test: `TypeMetadataBoundTest.oversizedPlacementOrReplicaTypesAreNotRetained`. Verification: `.\mvnw.cmd test` (99 tests, 0 failures).
