---
id: SEC-004
title: "Bind control-plane messages to configured peers and expected epochs"
category: bug
severity: high
status: fixed
labels: [security, cluster-membership, split-brain]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:194"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:649"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:654"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:788"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:868"
created: 2026-11-30
---

## Description

The transport accepts any `HELLO` identity on an inbound socket, and the node trusts the ids inside `LEAVE`, `HEARTBEAT`, `PLACEMENT`, `STATE_SYNC`, `STATE_ACK`, `TRANSFER_ACK`, and replies. `STATE_ACK` is not checked against the current replica; `TRANSFER_ACK` is not checked against the move target or epoch; RPC replies are matched only by predictable request id. A non-member client can mark a live peer dead, forge placements, complete a flush that was never replicated, or finish a move the target never performed.

## Reproduction

Raw client named `evil` connects to node `a`:

1. Send `LEAVE("b")`; `b` is removed although it is alive.
2. Send `STATE_SYNC` claiming `ownerNode = "evil"` with a huge epoch, then `STATE_ACK` for an actor; `flush` returns success without a live replica.
3. Send `TRANSFER_ACK(actor, epoch=999)` for a pending move; the owner drops its only local copy.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\om-security-r2\ExploitRepro.java`, plus `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-correct\DeadReplicaAckRepro.java`.

## Expected

Only configured members may join; each state-changing frame is applied only when its claimed identity matches the session and the expected peer/epoch. Acks complete an operation only from the peer that was asked, for the operation's epoch/version.

## Actual

Any identity is registered, `LEAVE`/heartbeat/placement/sync are accepted from it, and acks are applied without sender or epoch correlation.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:194` — inbound handshake passes `expectedPeer = null`.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:247` — registers whatever id arrived.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:649` — `LEAVE` ignores the session and membership.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:654` — `STATE_ACK` dispatched without `from`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:788` — marks any ack version, even above the cell version.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:868` — `TRANSFER_ACK` matched by actor only, no target/epoch.

## Acceptance Criteria

- [ ] A `HELLO` outside `{self} ∪ configured peers` is rejected and cannot change liveness, directory, or dead state.
- [ ] `LEAVE`/`HEARTBEAT`/`PLACEMENT`/`STATE_SYNC` are applied only from the claimed member session.
- [ ] `STATE_ACK` only from the current replica and not ahead of the cell version; `TRANSFER_ACK` only from the target with the matching epoch; push/RPC replies only from the expected peer.
- [ ] Regression tests send forged and stale frames and assert they have no effect.
- [ ] Full suite passes.

## Fix

The transport now maintains an allowlist of `{self} ∪ configured peers}` and rejects any other `HELLO` during handshake. The node validates the claimed identity of `HEARTBEAT`, `LEAVE`, `PLACEMENT`, and `STATE_SYNC` against the session sender; `STATE_ACK` is accepted only from the current replica and not ahead of the local version; `TRANSFER_ACK` only from the move target with the matching epoch; `MAILBOX_PUSH_ACK` only from the push target/epoch; and RPC replies only from the peer the request was sent to.

Test: `ControlPlaneIdentityTest.anUnknownHelloIsRejectedAndTheSocketClosed`; existing protocol tests now configure their raw peers. Verification: `.\mvnw.cmd test` (60 tests, 0 failures).
