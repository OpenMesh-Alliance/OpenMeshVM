---
id: BUG-056
title: "Release the reserved snapshot when a flush is rejected by the waiter cap"
category: bug
severity: low
status: fixed
labels: [flush, durability, resource-limit]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:651"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:244"
created: 2026-12-01
---

## Description

`beginFlush` reserves an in-flight full snapshot and only then registers the waiter. When the node-wide waiter cap rejects the registration, the reservation is left set although its snapshot was never sent. A later flush at the same state and mailbox version reuses that reserved id, sends nothing, and times out even though the replica is healthy.

## Reproduction

With `maxFlushWaiters(1)`: start a flush that waits on a slow replica, advance the actor, and issue a second flush that hits the cap. After the first completes, a third flush reuses the never-sent snapshot id and fails with `flush timed out` instead of sending a fresh snapshot.

## Expected

A rejected flush releases its reservation; the next flush either sends a fresh snapshot or is rejected by the cap, never waits for an impossible ack.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:651` — reservation taken before registration.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:244` — `reserveFlushSnapshot` skips sending while an in-flight id is present.

## Acceptance Criteria

- [x] A cap-rejected flush aborts its reserved snapshot.
- [x] A flush after a cap rejection sends a fresh snapshot and completes (or is rejected by the cap) instead of timing out.
- [x] The project's build and test suite pass.

## Fix

## Fix

`beginFlush` aborts a reservation it created (`reservation.send() == true`) when the waiter cap rejects the registration; a reused in-flight reservation belongs to another waiter and is left alone. `FlushCapReservationTest` drives a silent replica, fills the single waiter slot, advances the actor, and asserts the rejected flush leaves no in-flight snapshot (`inFlightFlushSnapshot == 0`).

Verification: `.\mvnw.cmd test`.
