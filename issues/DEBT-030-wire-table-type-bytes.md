---
id: DEBT-030
title: "Add wire type bytes to the documented protocol table"
category: debt
severity: medium
status: fixed
labels: [documentation, wire-protocol, interoperability]
files:
  - "docs/specs/SPEC-openmesh-vm.md:113"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:26"
created: 2026-12-01
---

## Description

The wire table lists message names but not their type bytes, and its row order diverges from the numeric values from `MAILBOX_PUSH_ACK` onward (`MOVE` is row 12 but byte 12 is `MOVE`; the table listed `MAILBOX_PUSH_ACK` first). A third-party implementer cannot build a compatible codec from the spec and can swap types.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:113` — table without type bytes.
- `src/main/java/org/openmesh/vm/transport/Codec.java:26` — the authoritative constants (MOVE=12, MAILBOX_PUSH_ACK=18).

## Acceptance Criteria

- [ ] Every message lists its numeric type byte in numeric order, matching `Codec`.
- [ ] No behavior change.

## Fix

## Fix

Documentation-only: SPEC §3 now states that the runtime is one class by design up to about 3,000 lines, `tasks/plan.md` uses the same boundary, the `ProtocolException` contract and Task 4 acceptance match decode-to-`Unknown`, the wire table carries numeric type bytes in order, §2.3 matches the empty-mailbox tick, and §3.2 names the platform reader/writer threads.

Verification: `.\mvnw.cmd test`; no code behavior changed.
