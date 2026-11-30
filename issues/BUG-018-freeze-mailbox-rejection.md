---
id: BUG-018
title: "Resolve the freeze-versus-mailbox-bound contradiction"
category: bug
severity: medium
status: fixed
labels: [migration, mailbox, contract]
files:
  - "docs/specs/SPEC-openmesh-vm.md:64"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:192"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:510"
created: 2026-11-30
---

## Description

The spec promises that messages arriving during a freeze are always enqueued and never rejected. The bounded mailbox rejects at `maxMailboxSize` even while frozen, and a local tell is dropped with only a `DEBUG` log. Under a full mailbox, a move can therefore silently lose messages that the migration contract says are preserved.

## Reproduction

Freeze an actor with a full mailbox, send a local tell; observe the counter unchanged and no `TELL_ACK` for the remote path.

## Expected

Either the freeze path preserves overflow messages (spill/block) or the spec explicitly permits rejection at the configured bound and documents the resulting loss semantics and logging.

## Actual

The cell returns false and the caller drops the local message; remote sends are retried until expiry.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:64` — "still enqueued (not rejected)".
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:192` — full mailbox returns false.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:510` — local tell is dropped at `DEBUG`.

## Acceptance Criteria

- [ ] A freeze with a full mailbox either preserves the message or the spec documents rejection and loss semantics.
- [ ] The losing path logs at `WARN` with actor/message id.
- [ ] A regression test covers local and remote tells during a full freeze.
- [ ] Full suite passes.

## Fix

The contract now matches the implementation: during a freeze, messages are enqueued until the configured mailbox bound is reached; then the message is rejected and the existing rate-limited `WARN` is emitted, exactly like a running actor. This was documented in SPEC §2.4 and the README limitations.

Verification: `.\mvnw.cmd test` (73 tests, 0 failures); `MailboxBoundTest` pins the rejection behavior.
