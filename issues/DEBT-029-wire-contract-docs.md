---
id: DEBT-029
title: "Align the ProtocolException contract and plan text with unknown-type handling"
category: debt
severity: low
status: open
labels: [documentation, wire-protocol]
files:
  - "src/main/java/org/openmesh/vm/transport/ProtocolException.java:3"
  - "tasks/plan.md:37"
  - "tasks/plan.md:100"
created: 2026-12-01
---

## Description

`ProtocolException` says it is raised when a frame cannot be decoded into a known message, but `Codec.decode` returns `WireMessage.Unknown` for an unknown type and the transport skips it. `tasks/plan.md` still lists "unknown type raises a typed exception" as acceptance and reports "89 tests" as the verification while the suite is 135.

## Evidence

- `src/main/java/org/openmesh/vm/transport/ProtocolException.java:3` — stale contract.
- `tasks/plan.md:37` — stale acceptance.
- `tasks/plan.md:100` — stale test count.

## Acceptance Criteria

- [ ] The exception Javadoc and the plan state decode-to-`Unknown`/skip and encode-reject.
- [ ] The plan's verification entry is updated or marked historical.
- [ ] No behavior change.

## Fix
