---
id: BUG-058
title: "Serialize the move handoff with failure so a late ack cannot dispose the source"
category: bug
severity: high
status: fixed
labels: [migration, race, data-loss]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1697"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1736"
created: 2026-12-01
---

## Description

`finishMove` removed the context but ignored whether it still owned it, and the push/transfer ack paths closed the source cell before checking that the move was still current. A `MAILBOX_PUSH_ACK` or `TRANSFER_ACK` racing the move deadline or target death could dispose the source after `failMove` had already told the caller the move failed and restored the cell — recreating BUG-033's "no live copy" outcome.

## Expected

The handoff and failure are serialized: once a move is failed, a late ack does nothing; once the handoff starts, the timeout cannot close the cell underneath it.

## Actual

Both paths raced on the context and the closed cell.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1697` — `finishMove` ignored `moves.remove`'s result.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1736` — the ack path closed the cell without re-checking the context.

## Acceptance Criteria

- [x] `finishMove` aborts unless it removes its own context.
- [x] Ack handlers and `failMove` hold the same context lock; a closed cell is never left behind by a failed move.
- [x] The project's build and test suite pass.

## Fix

`initiateMove`, `onTransferAck`, `onMailboxPushAck`, and `failMove` perform the post-freeze checks, handoff, close/drain, and unwind under `synchronized (context)`. `finishMove` returns false when `moves.remove(id, context)` fails and callers only complete the future on success.

Verification: `.\mvnw.cmd test` (move/failover tests green).
