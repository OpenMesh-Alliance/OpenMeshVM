---
id: DEBT-008
title: "Make asynchronous write and handshake failures visible"
category: debt
severity: medium
status: fixed
labels: [observability, transport, diagnostics]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:349"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:365"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:217"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:594"
created: 2026-11-30
---

## Description

The asynchronous outbound worker logs connect/write failures at `DEBUG`, so `STATE_SYNC`, `TRANSFER`, `MOVE`, or `LEAVE` frame loss is invisible; `Node.send()` returns true after enqueue, so its `WARN` never sees a socket failure and the node may mark a mailbox synced that never left. Peer-id/handshake mismatches also only surface as a dead node after the timeout.

## Reproduction

Durable actor, flush, abrupt peer death, then tell: only `FINE [TcpTransport] send to b failed` is captured. A node `a` configured with peer `b` and node `c` configured with peer `a` shows only "node b/a is dead" and `STATUS dead=1`, with no mismatch diagnostic.

## Expected

Non-heartbeat outbound failures log `WARN` with peer and message type; handshake mismatch logs expected vs actual peer id; heartbeats stay at `DEBUG`.

## Actual

All are `DEBUG` or absent.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:349` — outbound worker catch.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:365` — logs at `DEBUG`.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:217` — expected-peer mismatch exception.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:594` — mailbox marked synced on enqueue success.

## Acceptance Criteria

- [ ] Non-heartbeat connect/write failures emit `WARN` with peer and frame type; heartbeat failures remain `DEBUG`.
- [ ] Handshake id mismatch emits `WARN` with expected and actual ids.
- [ ] A test captures both warnings.
- [ ] Full suite passes.

## Fix

The outbound writer logs non-heartbeat connect/write failures at `WARN` with peer, frame type, and the wrapped cause (which now includes the expected/actual peer on a mismatch); heartbeat failures remain `DEBUG`. Inbound handshake rejections already log at `WARN` at the transport boundary.

Test: `TransportFailureLogTest.aFailedNonHeartbeatWriteIsVisible`. Verification: `.\mvnw.cmd test` (73 tests, 0 failures).
