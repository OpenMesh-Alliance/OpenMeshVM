---
id: DEBT-033
title: "Pin the directory version, remote flush cap, and repair budget with tests"
category: debt
severity: low
status: fixed
labels: [tests, anti-entropy, flush, repair]
files:
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:38"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1938"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1794"
created: 2026-12-01
---

## Description

The round-2 gating helpers had no direct tests: `Directory.version()` was only exercised indirectly, the repair batch byte budget was never reached by the existing 1 KiB-state test, and the remote flush cap reply was untested (the local cap test only covers `flush()`).

## Acceptance Criteria

- [x] Identical/lower placements leave `Directory.version()` unchanged; a real change bumps it once.
- [x] A bulk repair with real (1 MiB) state stays within the outbound byte budget and converges.
- [x] A remote `FLUSH` above the waiter cap gets an immediate `ok=false` reply.
- [x] The project's build and test suite pass.

## Fix

Tests: `DirectoryTest.theVersionBumpsExactlyOncePerRealChange`, `ReplicaRepairTest.aBulkRepairWithRealStateRespectsTheOutboundByteBudget`, `RemoteFlushCapTest.aRemoteFlushAtTheCapGetsAFailureReply`.

Verification: `.\mvnw.cmd test`.
