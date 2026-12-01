---
id: QOL-007
title: "Stop promising immutability that payloadDirect cannot keep"
category: qol
severity: low
status: open
labels: [api, contract, message]
files:
  - "src/main/java/org/openmesh/vm/api/Message.java:10"
  - "src/main/java/org/openmesh/vm/api/Message.java:70"
created: 2026-12-01
---

## Description

The class Javadoc says actor code cannot mutate the runtime's mailbox copy, but `payloadDirect()` is public and returns the internal array, and it is used by the codec and node. Any caller can mutate a message that a concurrent snapshot or replica still references, contradicting the stated guarantee.

## Evidence

- `src/main/java/org/openmesh/vm/api/Message.java:10` — immutability claim.
- `src/main/java/org/openmesh/vm/api/Message.java:70` — public direct-array accessor documented only informally as internal.

## Acceptance Criteria

- [ ] The class contract is corrected (internal fast path explicitly unsafe) or the method is no longer reachable from the public API.
- [ ] A test asserts that public `payload()` access cannot alter a retained message.
- [ ] No behavior change for the runtime.

## Fix
