---
id: SEC-014
title: "Bound placement epochs and use checked increment arithmetic"
category: bug
severity: medium
status: fixed
labels: [security, directory, epoch, overflow, routing]
files:
  - "src/main/java/org/openmesh/vm/runtime/Placement.java:18"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:501"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1524"
created: 2026-12-01
---

## Description

Any positive `long` epoch is accepted, and moves/promotion add one without a checked bound. A member can publish `Long.MAX_VALUE`, permanently outrank legitimate placements on a node and make subsequent increments overflow.

## Reproduction

`EpochPoison` sends `Placement(actor,"a",Long.MAX_VALUE,...)`, then a normal move:

```
after forged placement epoch=9223372036854775807
move reported success
a directory after move=a@9223372036854775807
b directory after move=b@2
a query failed: actor is not on this node: victim
```

## Expected

Epochs above a documented safe maximum are rejected, increments use checked arithmetic, and overflow fails the operation without changing ownership.

## Actual

One forged placement strands routing until restart.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/Placement.java:18` — accepts any positive long.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980` — applies any higher placement.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:501` — unchecked `epoch + 1` for moves.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1524` — unchecked promotion increment.

## Acceptance Criteria

- [x] A `Long.MAX_VALUE` placement cannot prevent a later legitimate move.
- [x] An increment at the safe maximum fails cleanly without changing ownership.
- [x] A regression test covers both.

## Fix

Placement, state-sync, and transfer epochs must be positive and no higher than `Long.MAX_VALUE - 1_000_000`. Moves refuse to increment at the limit, so `Long.MAX_VALUE` cannot enter the directory and later arithmetic cannot overflow silently.

Test: `EpochBoundTest.aMaximumEpochPlacementCannotPoisonLaterMoves`. Verification: `.\mvnw.cmd test` (100 tests, 0 failures).

## Regression (2026-12-01)

The accepted maximum is still a poison value. A placement at exactly `MAX_EPOCH` is accepted and outranks a later legitimate move forever. `EpochCtrl poison` shows `a` stuck at `a@9223372036853775807` while `b` has `b@2`; queries from `a` fail.

Acceptance addition: bound an epoch relative to the actor's current epoch/owner, not only by an absolute constant; regression covers `MAX_EPOCH`, `MAX_EPOCH - 1`, and a normal move.

## Fix (2026-12-01)

`epochWithinStep` rejects a placement or replica sync whose epoch is more than `MAX_EPOCH_STEP` (1,000,000) above the epoch already known for that actor; legitimate moves and promotions advance by one, so only an arbitrary jump is refused. Promotion refuses a replica whose epoch is already at `MAX_EPOCH`. Placements and syncs from a peer that missed many moves while partitioned still converge.

Test: `EpochBoundTest.anEpochAtTheAbsoluteLimitCannotPoisonLaterMoves` pushes `MAX_EPOCH` and `MAX_EPOCH - 1`, asserts the directory keeps epoch 1, and then performs a normal move to epoch 2. Verification: `.\mvnw.cmd test` (120 tests, 0 failures).


## Regression (2026-12-01, round 2)

The relative bound only applies when the actor is already known. A placement or state sync for an actor with no existing placement still only has the absolute cap, so `MAX_EPOCH` (and `MAX_EPOCH - 1`) is accepted and permanently reserves an id before it is created.

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2207` - `epochWithinStep` returns true when no placement exists.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1209` and `:1305` - both ingress paths use it.
- Repro: a member sends `Placement("squat", "evil", MAX_EPOCH)`; `createActor("squat", ...)` then throws `actor already exists: squat`.

Acceptance: an unknown actor also has a small fresh-epoch bound; a regression poisons an id before creation and then creates and moves it successfully.

## Fix (2026-12-01, round 2)

`epochWithinStep` now applies the same 1,000,000 bound to an actor with no known placement, so one frame can no longer reserve an uncreated id at the absolute limit. Legitimate actors start at epoch 1, so only an arbitrary jump is refused. `EpochBoundTest.aPoisonedUnknownIdCanStillBeCreated` poisons a fresh id through both `PLACEMENT` and `STATE_SYNC`, asserts both are rejected, then creates and moves that id.

Verification: `.\mvnw.cmd test`.

## Residual risk (2026-12-01, final scan)

A fresh-id null can still be poisoned at exactly the fresh bound (1,000,000) by a configured member; distinguishing that from a legitimate late-join placement requires authentication, an explicit v0 non-goal (SPEC 11). The absolute MAX_EPOCH poison and the arbitrary +1,000,000 move block are rejected.

