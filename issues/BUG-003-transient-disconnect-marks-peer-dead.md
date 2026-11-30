---
id: BUG-003
title: "Do not permanently mark a live peer dead on a transient disconnect"
category: bug
severity: high
status: fixed
labels: [failure-detection, split-brain]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:121"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:670"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:674"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:497"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:289"
created: 2026-11-30
---

## Description

Any TCP EOF or I/O error calls `markDead` immediately. `markDead` adds the peer to a permanent `dead` set, and `onHeartbeat` ignores all later heartbeats from a dead peer. A single socket reset therefore promotes the peer's replicas and removes a live node from the cluster, bypassing the documented failure timeout and increasing split-brain risk.

## Reproduction

1. Two nodes with a durable actor on `a` and a replica on `b`.
2. Drop or reset the TCP connection between them while both JVMs stay alive (for example, close the session sockets).
3. Observe `b` promote the actor immediately; send heartbeats from `a` afterwards and observe they are ignored.

The disconnect callback itself is covered by `TcpTransportTest.noticesAbruptDisconnect`; the permanent `dead` behavior follows from the code path below.

## Expected

A disconnect is only evidence that a connection ended. Death is declared after `failureTimeout` without a valid heartbeat, and a valid heartbeat from a live peer keeps or restores it as alive.

## Actual

`onPeerDisconnected` calls `markDead(peer)` synchronously; `markDead` inserts into `dead` and has no removal path; `onHeartbeat` returns early when `dead.contains(peer)`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:121` — registers the disconnect handler.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:670` — handler calls `markDead(peer)`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:674` — `dead.add(peer)` is permanent.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:497` — heartbeats from dead peers are ignored.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:289` — the handler runs on any EOF/IO error.
- `docs/specs/SPEC-openmesh-vm.md:78` — death is defined by the heartbeat timeout.

## Acceptance Criteria

- [ ] A transient socket close does not permanently mark an otherwise live peer dead.
- [ ] A valid heartbeat can keep/restore liveness, and no premature promotion occurs.
- [ ] A regression test closes and reconnects the transport and asserts the actor stays on its owner.

## Fix

The transport disconnect callback now only logs. Liveness is decided exclusively by the heartbeat timeout (or an explicit `LEAVE`), matching the spec, so a socket reset no longer permanently removes a live peer or promotes its replicas. A test/admin hook can drop a session without killing the node.

Test: `TransientDisconnectTest.aTransientSocketCloseDoesNotKillALivePeer` closes the session and asserts the peer stays alive through more than one failure timeout with no promotion. Verification: `.\mvnw.cmd test` (37 tests, 0 failures).
