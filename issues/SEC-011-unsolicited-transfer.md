---
id: SEC-011
title: "Accept TRANSFER only from the current owner of the moved actor"
category: bug
severity: high
status: fixed
labels: [security, migration, authorization]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1171"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1185"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1230"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1235"
created: 2026-12-01
---

## Description

`onTransfer` checks only that the epoch is higher. Any configured member can install state into an actor it does not own, replace the live cell, strip its replica, and receive a `TRANSFER_ACK`. The sender is never compared with the actor's current owner or a matching move.

## Reproduction

`MigrationAuth` sends `Transfer(victim, epoch=2, durable=false, state=777)` from peer `evil` to node `a`:

```
before: value=0 epoch=1
after transfer: value=777 epoch=2 replicas=0
```

The follow-up forged `MAILBOX_PUSH` raises the value to 1277.

## Expected

A transfer is applied only when `from` is the current owner and the epoch is the expected next epoch, or when the target has a matching in-progress move from that owner.

## Actual

Any configured member can rewrite any live actor and remove its durability.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1171` — `from` is parsed but never authorized.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1185` — only the epoch is checked.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1230` — `cells.put` replaces the live cell.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1235` — `replicas.remove` drops durability.

## Acceptance Criteria

- [x] A forged transfer leaves the existing value, epoch, durability, and replica unchanged and sends no ack.
- [x] A legitimate move still transfers byte-identically.
- [x] A regression test sends an unsolicited transfer and verifies it has no effect.

## Fix

`onTransfer` now requires the sender to be the directory's current owner and the transfer epoch to be exactly the owner's next epoch. Anything else is rejected before allocation or replacement.

Test: `TransferAuthorizationTest.aConfiguredMemberCannotOverwriteAnActorItDoesNotOwn`. Verification: `.\mvnw.cmd test` (91 tests, 0 failures).

## Residual risk (2026-12-01, final scan)

The transfer guard is only as strong as the directory: a configured member can first forge a PLACEMENT or STATE_SYNC that names itself owner (see SPEC 11, member-trust limitation), after which this check passes. Authentication/authorization are explicit v0 non-goals; the runtime now documents the residual instead of implying member forgery is prevented.

