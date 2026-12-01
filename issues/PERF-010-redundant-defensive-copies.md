---
id: PERF-010
title: "Remove redundant state clones on replica and query paths"
category: debt
severity: medium
status: fixed
labels: [allocation, replication, query, copies]
files:
  - "src/main/java/org/openmesh/vm/runtime/ReplicaData.java:12"
  - "src/main/java/org/openmesh/vm/runtime/ReplicaData.java:17"
  - "src/main/java/org/openmesh/vm/runtime/StateSnapshot.java:14"
  - "src/main/java/org/openmesh/vm/runtime/StateSnapshot.java:19"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1101"
created: 2026-12-01
---

## Description

Received `STATE_SYNC` state is already a fresh decoded array, but `ReplicaData` clones it and clones again on every `state()` access; promotion calls `state()` twice. `StateSnapshot` likewise clones in the constructor and again in the accessor, while both query paths already pass fresh arrays. Query polling is the README-recommended usage pattern.

## Expected

Internal construction from an owned fresh array performs no extra clone; external access remains safe.

## Actual

Each replica sync allocates an extra state array; each query allocates three copies of the state.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ReplicaData.java:12` — constructor clones decoded state.
- `src/main/java/org/openmesh/vm/runtime/ReplicaData.java:17` — accessor clones again.
- `src/main/java/org/openmesh/vm/runtime/StateSnapshot.java:14` — constructor clones.
- `src/main/java/org/openmesh/vm/runtime/StateSnapshot.java:19` — accessor clones again.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1101` — sync passes the decoded array.

## Acceptance Criteria

- [x] A received sync results in one state allocation.
- [x] A local or remote query results in one state copy.
- [x] A regression probe shows the reduced allocation without exposing mutable internal arrays.

## Fix

`ReplicaData` no longer clones the decoded state or clones on every accessor call. `StateSnapshot` is now an immutable class whose public constructor still copies caller input, while internal query paths transfer their freshly allocated state via a trusted factory; repeated `state()` reads no longer clone.

Test: `SnapshotCopyTest.publicSnapshotsCopyTheirInputButTrustedPathsDoNot` and `replicaDataTakesOwnershipOfTheDecodedArray`. Verification: `.\mvnw.cmd test` (110 tests, 0 failures).
