---
id: DEBT-035
title: "Test the encoded-frame and snapshot-size guards"
category: debt
severity: medium
status: open
labels: [tests, wire-protocol, guards]
files:
  - "src/main/java/org/openmesh/vm/transport/Codec.java:212"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:891"
created: 2026-12-01
---

## Description

`Codec` enforces `MAX_BYTES` after encoding and `OpenMeshNode` aborts an over-limit snapshot, but
no test exercises either guard. A regression could close a session with an oversized frame or mark
a rejected snapshot as sent, reintroducing the SEC-007/DEBT-015 mailbox-loss mode.

## Reproduction

`n/a — static finding`; `CodecTest` covers mailbox-count and negative-length rejection only.

## Expected

A test encodes an aggregate frame larger than `MAX_BYTES` and asserts `ProtocolException`; a
runtime test with an over-limit snapshot asserts the mailbox stays unsynced and a WARN is logged.

## Actual

Both guards are untested.

## Evidence

- `src/main/java/org/openmesh/vm/transport/Codec.java:212` — encode cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:891` — snapshot abort.
- DEBT-015 acceptance listed the encode behavior but added no test.

## Acceptance Criteria

- [ ] Over-limit encoding throws `ProtocolException`.
- [ ] An over-limit snapshot keeps the mailbox unsynced and logs a WARN.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
