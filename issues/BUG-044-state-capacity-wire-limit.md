---
id: BUG-044
title: "Reject state capacities that cannot fit a STATE_SYNC or TRANSFER frame"
category: bug
severity: medium
status: fixed
labels: [configuration, replication, wire-limit]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1869"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:754"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:209"
created: 2026-12-01
---

## Description

`Builder.stateCapacity` only enforces a lower bound. It accepts a state block larger than `Codec.MAX_BYTES`, so a durable actor can never send a complete state snapshot and a move can never fit either.

## Reproduction

`LargeStateConfigRepro` configures 17 MiB:

```
build accepted stateCapacity=17825792 (wire max=16777216)
replica snapshot for big-1 exceeds the wire frame limit (17825785); keeping the mailbox unsynced
flush failed: flush timed out for big-1
replicaOnB=true unsynced=1
```

## Expected

The builder rejects a state capacity that leaves no room for the frame overhead, or creation fails immediately with a clear error.

## Actual

The actor is created and reports a replica, but its state can never be replicated or moved; failover promotes the old empty replica.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1869` — only `bytes >= 64` is checked.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:754` — oversized snapshots stay unsynced.
- `src/main/java/org/openmesh/vm/transport/Codec.java:209` — encoded frames above `MAX_BYTES` are rejected.

## Acceptance Criteria

- [x] An unreplicable state capacity is rejected at build time.
- [x] A maximum-sized valid state still replicates and moves.
- [x] A regression test covers the rejected configuration.

## Fix

`stateCapacity` is capped below `Codec.MAX_BYTES` with frame headroom, and `build()` rejects configurations where state plus mailbox budgets cannot fit one frame.

Test: `StateCapacityConfigTest.aStateCapacityLargerThanTheWireFrameIsRejected` and `stateAndMailboxBudgetsMustTogetherFitTheFrame`. Verification: `.\mvnw.cmd test` (106 tests, 0 failures).
