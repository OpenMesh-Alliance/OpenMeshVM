---
id: SEC-019
title: "Sanitize placement and state-sync metadata before logging it"
category: bug
severity: medium
status: open
labels: [security, logging, placement]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1196"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1261"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:921"
created: 2026-12-01
---

## Description

`PLACEMENT` and `STATE_SYNC` fields are attacker-controlled and are interpolated verbatim into warnings; the generic handler catch also logs the whole message record. A configured member can forge log levels with newlines and force multi-megabyte records, which the handshake path already rejects via `displayId`.

## Reproduction

A member sends `PLACEMENT(actor, "<1 MiB with \\nSEVERE ...>", ...)` or `STATE_SYNC(..., ownerNode = "<1 MiB with \\n>")`; the resulting WARNING is over 1,000,000 characters and contains a forged line. A `PLACEMENT` with epoch 0 makes the handler throw and logs the full record, including the attacker `type` string.

## Expected

Untrusted ids are bounded and single-line before logging; handler failures name the message type, not its full record.

## Actual

Raw attacker strings and full records reach the log.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1196` — unknown placement node id logged raw.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1261` — mismatched sync owner logged raw.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:921` — handler catch logs the whole message.

## Acceptance Criteria

- [ ] Placement `nodeId` and sync `ownerNode` are bounded and sanitized in every log line.
- [ ] Handler failures never serialize the full frame.
- [ ] A regression sends a 1 MiB id with a newline and asserts bounded single-line records.
- [ ] The project's build and test suite pass.

## Fix
