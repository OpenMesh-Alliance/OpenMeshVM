---
id: BUG-023
title: "Bootstrap and reconcile the placement directory for late joiners"
category: bug
severity: high
status: fixed
labels: [location-transparency, membership, directory]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:147"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:223"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:11"
created: 2026-11-30
---

## Description

Placements are a one-shot broadcast at create/move time. A node that starts later, or misses a broadcast, never learns existing actors: `start()` exchanges only liveness, there is no directory query/join message, and broadcasts are fire-and-forget. Location transparency depends on never missing a single broadcast.

## Reproduction

`LateJoin`: start A with B down, create actors on A, then start B. Both see each other alive, but `B.placement(actor)` is empty and `B.query` fails with unknown actor.

## Expected

Session establishment and/or a periodic anti-entropy message exchange current placements; a late-start node can route to all existing actors.

## Actual

No bootstrap/anti-entropy.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:147` — start seeds only liveness.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:223` — one-shot placement broadcast.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:11` — no snapshot/merge API.

## Acceptance Criteria

- [ ] A node started after actors exist can query/route to them.
- [ ] A missed placement is repaired on reconnect/periodically.
- [ ] Late-start and lost-broadcast tests pass.
- [ ] Full suite passes.

## Fix

On first contact (and after rejoin) a node sends its current placements to the peer; the late joiner learns existing actors without waiting for a new broadcast.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
