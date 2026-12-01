---
id: DEBT-032
title: "Document the platform reader/writer threads in the threading section"
category: debt
severity: low
status: fixed
labels: [documentation, transport, threading]
files:
  - "docs/specs/SPEC-openmesh-vm.md:148"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:418"
created: 2026-12-01
---

## Description

SPEC §3.2 still says transport reads use virtual threads. The BUG-048 fix moved each peer's socket reader and outbound writer to platform daemon threads; only accept, handshake, and the write watchdog stay virtual. Operators sizing threads from the spec get the wrong model.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:148` — "virtual threads for accept/read".
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:418` — `Thread.ofPlatform()` for reader and writer.

## Acceptance Criteria

- [ ] §3.2 names the platform per-peer reader/writer and the virtual accept/handshake/watchdog.
- [ ] No behavior change.

## Fix

## Fix

Documentation-only: SPEC §3 now states that the runtime is one class by design up to about 3,000 lines, `tasks/plan.md` uses the same boundary, the `ProtocolException` contract and Task 4 acceptance match decode-to-`Unknown`, the wire table carries numeric type bytes in order, §2.3 matches the empty-mailbox tick, and §3.2 names the platform reader/writer threads.

Verification: `.\mvnw.cmd test`; no code behavior changed.
