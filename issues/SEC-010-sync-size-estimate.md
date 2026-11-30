---
id: SEC-010
title: "Use the exact STATE_SYNC wire size before marking a snapshot synced"
category: security
severity: medium
status: fixed
labels: [replication, framing, resource-limit]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:690"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:120"
created: 2026-11-30
---

## Description

The frame-limit guard estimated `1 KiB + state + payloads` and ignored per-string length prefixes and per-message headers. A snapshot under the estimate could still encode over `Codec.MAX_BYTES`, be rejected by the receiver, and leave the owner believing the replica was current.

## Reproduction

Use long actor/node/type/sender names and many small mailbox messages: the estimate omits 4 bytes per string and 16 bytes per message, so the encoded frame exceeds the limit while the estimate fits.

## Expected

The guard uses the exact encoded size, including the type byte, every string length prefix, and every mailbox entry header.

## Actual

Approximate estimate could undercount by kilobytes on large mailboxes.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:690` — byte sum only.
- `src/main/java/org/openmesh/vm/transport/Codec.java:120` — actual `STATE_SYNC` layout.

## Acceptance Criteria

- [ ] The size helper accounts for every field and length prefix.
- [ ] A unit test asserts the helper equals `Codec.encode(STATE_SYNC).length`.
- [ ] Oversized snapshots stay unsynced with a warning and are retried later.
- [ ] Full suite passes.

## Fix

`OpenMeshNode.stateSyncSize` mirrors the codec exactly: type, actor/owner/type strings, epoch, flags, state version, mailbox version, state bytes, mailbox count, and each message id/sender/payload. `sendSync` refuses to send or mark the snapshot if the exact size exceeds the frame limit.

Test: `StateSyncSizeTest.theSizeEstimateMatchesTheEncodedFrameExactly`. Verification: `.\mvnw.cmd test` (89 tests, 0 failures).
