---
id: BUG-035
title: "Do not mark configured peers alive before the first heartbeat"
category: bug
severity: high
status: fixed
labels: [liveness, health, replica-selection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:169"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:238"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1553"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:387"
  - "docs/specs/SPEC-openmesh-vm.md:48"
created: 2026-12-01
---

## Description

`start()` seeds every configured peer into `alive` and `lastSeen`. `isAlive` therefore reports an unreachable peer as alive, health reports it healthy, and `chooseReplica` selects it. A durable actor created in this window is unprotected while reporting `unreplicatedDurableActors=0`.

## Reproduction

`StartupAlive` starts node `a` with peer `b` on a closed port:

```
immediately after start: isAlive(b)=true
after create: health.unreplicated=0
flush failed: IllegalStateException: flush timed out for a-1
after 1s: isAlive(b)=false unreplicated=1
```

## Expected

A peer is alive only after contact within the failure timeout; alternative wording is acceptable only if health and replica selection distinguish configured-but-uncontacted peers.

## Actual

Uncontacted peers are treated as live replicas until the first timeout.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:169` — start seeds all peers into `alive`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:238` — durable creation immediately chooses a replica.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1553` — `chooseReplica` trusts `alive`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:387` — `isAlive` promises heartbeat-based liveness.
- `docs/specs/SPEC-openmesh-vm.md:48` — the replica must be on another live node.

## Acceptance Criteria

- [x] An unreachable peer is not reported alive or selected as a replica before first contact.
- [x] Health reports the actor as unreplicated until a real replica exists.
- [x] A regression test covers startup with a closed peer port.

## Fix

`start()` no longer seeds configured peers into `alive`. A peer becomes a replica candidate only after a heartbeat/contact. Durable actors created before contact remain unreplicated and `flush` throws instead of returning a false-success version. First contact and rejoin schedule replica assignment for local durable actors that still have no replica.

Tests: `StartupLivenessTest.anUncontactedPeerIsNotAliveOrAReplica`; existing replication/failover tests now await contact, and single-node no-replica tests assert the clear failure. Verification: `.\mvnw.cmd test` (94 tests, 0 failures).
