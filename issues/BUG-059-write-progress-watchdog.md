---
id: BUG-059
title: "Base the write watchdog on progress, not total frame duration"
category: bug
severity: medium
status: fixed
labels: [transport, availability, watchdog]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:43"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:184"
created: 2026-12-01
---

## Description

The watchdog closed a session when a single `write` had run for more than 5 s, measured from the start of the whole frame. A large `STATE_SYNC`/`TRANSFER` on a slow but steadily reading link takes longer than 5 s and was killed mid-transfer, so replication, flush, and moves could never complete on slow links.

## Expected

A peer that keeps reading is not disconnected; a peer that stops reading is.

## Actual

Total frame duration decided, regardless of progress.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:43` — fixed 5 s.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:184` — the timestamp was set once per frame.

## Acceptance Criteria

- [x] The watchdog uses a last-progress timestamp updated while bytes are written.
- [x] A unit test asserts a large frame reports progress in chunks.
- [x] The project's build and test suite pass.

## Fix

`Codec.writeFrame` writes the frame in 32 KiB chunks and invokes a progress callback after each; `Session.write` updates `writeProgressNanos` from it, and `writeBlockedLongerThan` measures from the last progress. A package-private `writeTimeoutNanos` hook lets tests shrink the deadline.

Tests: `CodecTest.writeFrameReportsProgressInChunks`, `SlowWriteProgressTest.aSlowButProgressingReaderIsNotDisconnected`. Verification: `.\mvnw.cmd test`.
