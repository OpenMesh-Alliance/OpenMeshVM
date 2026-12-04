---
id: SEC-018
title: "Sanitize and bound untrusted metadata before logging it"
category: bug
severity: medium
status: open
labels: [security, logging, input-validation]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:334"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1184"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1001"
created: 2026-12-01
---

## Description

Handshake rejection, placement/sync validation, and handler-failure logs interpolate untrusted
fields verbatim. A node id or owner id may contain newlines, control characters, or be up to the
frame limit, so an unauthenticated (handshake) or misbehaving member (placement/sync) can forge log
lines, inject terminal escapes, or force multi-megabyte log records. Handler failures also log
`message.toString()`, serializing the whole decoded frame.

## Reproduction

A raw client sends `Hello("x\nWARNUNG: [a] FORGED LOG LINE", 999)`; the warning contains two
lines. A member sends a `PLACEMENT`/`STATE_SYNC` with a newline-containing node id; the rejection
is logged raw.

## Expected

Untrusted metadata is validated/bounded (length, no C0/C1/U+2028/U+2029) and rendered in a
single bounded line; handler failures log the message type, not the whole frame.

## Actual

Raw interpolation, unbounded fields.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:334` — first-frame/version logs.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1184` — placement node id.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1001` — `message.toString()`.
- `src/main/java/org/openmesh/vm/transport/Codec.java:329` — strings up to the frame limit.

## Acceptance Criteria

- [ ] Every rejection/handler-failure log record is one line and under 512 characters.
- [ ] Tests send newline-containing and oversized ids; the full frame is never serialized.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
