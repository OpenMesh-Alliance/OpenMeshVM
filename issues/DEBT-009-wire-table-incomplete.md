---
id: DEBT-009
title: "Make the wire-format documentation match all 18 message types"
category: debt
severity: medium
status: fixed
labels: [documentation, protocol, interoperability]
files:
  - "docs/specs/SPEC-openmesh-vm.md:114"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:42"
  - "src/main/java/org/openmesh/vm/transport/WireMessage.java:44"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:119"
created: 2026-11-30
---

## Description

Spec §3.1 documents 17 message types and an old `STATE_SYNC` field list. The codec has 18 types (`MAILBOX_PUSH_ACK` type 18), `STATE_SYNC` carries `mailboxIncluded` and `mailboxVersion`, and the mailbox sub-encoding is undocumented. README points implementers at this table.

## Reproduction

Compare the §3.1 table with `WireMessage`/`Codec`; count 17 vs 18 and inspect `STATE_SYNC` encode/decode.

## Expected

§3.1 lists every message variant and every field, including mailbox encoding, and a parity test keeps the docs honest.

## Actual

`MAILBOX_PUSH_ACK` is missing; `STATE_SYNC` fields are stale.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:114` — incomplete table.
- `src/main/java/org/openmesh/vm/transport/Codec.java:42` — `MAILBOX_PUSH_ACK = 18`.
- `src/main/java/org/openmesh/vm/transport/WireMessage.java:44` — variant missing from docs.
- `src/main/java/org/openmesh/vm/transport/Codec.java:119` — extra sync fields.

## Acceptance Criteria

- [ ] §3.1 lists all 18 types and full field layouts, including mailbox encoding.
- [ ] A test or script asserts the documented type set matches `WireMessage`.
- [ ] Full suite passes.

## Fix

SPEC §3.1 now lists all 18 types, the current `STATE_SYNC` fields (`mailboxIncluded`, `mailboxVersion`), the epoch-tagged `MAILBOX_PUSH`/`MAILBOX_PUSH_ACK`, the mailbox sub-encoding (`id`, `sender`, payload), and the unknown-type decode/skip rule.

Verification: `.\mvnw.cmd test` (73 tests, 0 failures); the codec round-trip test covers all 18 variants.
