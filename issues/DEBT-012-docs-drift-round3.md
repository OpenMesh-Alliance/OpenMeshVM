---
id: DEBT-012
title: "Fix round-3 documentation drift in timer, codec, move, and placement text"
category: debt
severity: low
status: fixed
labels: [documentation]
files:
  - "docs/specs/SPEC-openmesh-vm.md:147"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:19"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:306"
  - "docs/specs/SPEC-openmesh-vm.md:120"
created: 2026-11-30
---

## Description

Four docs contradicted the code: §3.2 described one timer executor while there are two; the `Codec` Javadoc said unknown types are rejected while they decode to `Unknown` and are skipped; the `move` Javadoc promised a failed move always leaves the actor on the owner while a late timeout can leave two copies; and the SEC-004 claim that `PLACEMENT` is bound to the sender is not true (a move source announces the target).

## Reproduction

n/a — static documentation findings.

## Expected

Docs match the current timer/transport model, unknown-type behavior, move failure semantics, and the trusted-member placement model.

## Actual

As cited.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:147` — single timer claim.
- `src/main/java/org/openmesh/vm/transport/Codec.java:19` — unknown type rejected claim.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:306` — failed-move guarantee.
- `docs/specs/SPEC-openmesh-vm.md:120` — placement direction implies sender binding.

## Acceptance Criteria

- [ ] §3.2 names both executors and the isolation reason.
- [ ] `Codec` Javadoc matches decode-to-`Unknown`/skip/encode-reject.
- [ ] `move` Javadoc documents the two-copy timeout case.
- [ ] SPEC states that `PLACEMENT` is accepted from any configured member and why.
- [ ] Full suite passes.

## Fix

SPEC §3.2 now names the two scheduled executors and the isolation reason; the `Codec` Javadoc says unknown types decode to `Unknown` and are skipped while encoding is rejected; the `move` Javadoc documents the late-timeout two-copy case; and §3.1 states that `PLACEMENT` is accepted from any configured member because a move source announces the target, with members trusted in v0.

Verification: `.\mvnw.cmd test` (74 tests, 0 failures).
