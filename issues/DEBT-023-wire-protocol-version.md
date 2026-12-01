---
id: DEBT-023
title: "Carry a protocol version in HELLO and reject incompatible peers"
category: debt
severity: medium
status: open
labels: [wire-protocol, rolling-upgrade, compatibility]
files:
  - "src/main/java/org/openmesh/vm/transport/WireMessage.java:10"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:90"
  - "docs/specs/SPEC-openmesh-vm.md:159"
created: 2026-12-01
---

## Description

`HELLO` carries only a node id. Mixed-version rolling deploys and rollbacks exchange hand-encoded
frames with no compatibility check, so a version mismatch surfaces as a protocol error or a
misinterpreted frame instead of a clean rejection.

## Reproduction

1. Run an old and a new node with different frame layouts.
2. Connect them; the handshake succeeds and the first incompatible frame fails later.

## Expected

`HELLO` carries a protocol version; peers log/reject a mismatch with expected vs. actual. A
compatibility policy is documented and tested.

## Actual

No version is exchanged.

## Evidence

- `src/main/java/org/openmesh/vm/transport/WireMessage.java:10` — `Hello(String nodeId)`.
- `src/main/java/org/openmesh/vm/transport/Codec.java:90` — only the id is written.
- `docs/specs/SPEC-openmesh-vm.md:159` — version negotiation is a next step.

## Acceptance Criteria

- [ ] `HELLO` carries a protocol version and mismatches are rejected/logged.
- [ ] A test covers an old/new node pair.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
