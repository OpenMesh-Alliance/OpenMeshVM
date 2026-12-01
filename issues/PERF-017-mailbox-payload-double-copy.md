---
id: PERF-017
title: "Decode mailbox payloads without a second defensive copy"
category: debt
severity: medium
status: open
labels: [performance, allocation, codec, mailbox]
files:
  - "src/main/java/org/openmesh/vm/transport/Codec.java:378"
  - "src/main/java/org/openmesh/vm/api/Message.java:32"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1249"
created: 2026-12-01
---

## Description

`Codec.readMailbox` allocates the payload with `readBytes`, then `new Message(...)` clones it again. Every remote tell and every full `STATE_SYNC`/`TRANSFER`/`MAILBOX_PUSH` therefore retains two copies of each payload on the receiving node.

## Reproduction

A probe decodes a `STATE_SYNC` with a 100-message × 1 KiB mailbox in a warm loop and measures thread-allocated bytes: 218,816 B/op for a 102,400 B payload (≈2.14×).

## Expected

Decoding allocates the payload once; the public `Message` constructor keeps its defensive copy.

## Actual

Each decoded message allocates and copies the payload twice.

## Evidence

- `src/main/java/org/openmesh/vm/transport/Codec.java:378` — `readBytes` result passed to `new Message`.
- `src/main/java/org/openmesh/vm/api/Message.java:32` — constructor clones unconditionally.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1249` — same for a remote tell.

## Acceptance Criteria

- [ ] Decoding a 100 × 1 KiB mailbox allocates about one payload copy, not two.
- [ ] Public `Message.payload()` still returns a defensive copy and the wire format is unchanged.
- [ ] The project's build and test suite pass.

## Fix
