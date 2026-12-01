---
id: SEC-016
title: "Sanitize and bound rejected handshake identities before logging"
category: bug
severity: medium
status: fixed
labels: [security, logging, resource-exhaustion]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:289"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:293"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:328"
created: 2026-12-01
---

## Description

Handshake rejection logs interpolate the full decoded frame and the raw `nodeId`, which may contain newlines or up to 16 MiB of text. An unauthenticated client can forge log lines and force multi-MiB WARNING records.

## Reproduction

`FirstFrame` sends a non-Hello frame with a 500k-character type; the log line becomes 500,123 characters. `Boundary` sends a node id containing `\nSEVERE ...` and a 1 MiB id, producing an injected level line and a 1,000,072-character record.

## Expected

Rejected identities are length-bounded, control characters removed, and never serialize the full frame.

## Actual

Raw attacker strings reach the log.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:289` — full frame in the message.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:293` — raw node id.
- `src/main/java/org/openmesh/vm/transport/Codec.java:328` — 16 MiB string limit.

## Acceptance Criteria

- [x] Non-Hello rejections log only a sanitized, short id.
- [x] Control characters and oversized ids are rejected before logging.
- [x] A regression test asserts bounded single-line output.

## Fix

The handshake validates the identity before any log call: node ids must be 1-128 characters with no control characters (`TcpTransport.validNodeId`), and rejected identities are rendered through `displayId` (64 characters, control characters replaced). The "expected HELLO" message no longer serializes the decoded frame. Builder and transport configuration use the same validation.

Test: `HandshakeLogInjectionTest.rejectedHandshakeIdentitiesAreBoundedAndSingleLine` sends `evil\nSEVERE ...` and a 1,000,000-character id and asserts every captured log record is one line, shorter than 512 characters, and does not contain the injected text. Verification: `.\mvnw.cmd test` (121 tests, 0 failures).
