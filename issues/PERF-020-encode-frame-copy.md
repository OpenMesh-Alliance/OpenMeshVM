---
id: PERF-020
title: "Write encoded frames without a full-frame array copy"
category: debt
severity: low
status: fixed
labels: [performance, allocation, codec, transport]
files:
  - "src/main/java/org/openmesh/vm/transport/Codec.java:209"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:713"
created: 2026-12-01
---

## Description

`Codec.encode` copies the thread-local buffer into a new array with `toByteArray()`, and `Session.write` then writes it to the stream. Every outbound frame allocates and copies its full size, and the thread-local buffer keeps its high-water mark forever.

## Reproduction

A warm encode of a 100-message × 1 KiB `STATE_SYNC` allocates ~107 kB per operation for a ~105 kB frame.

## Expected

The outbound path writes the encoder buffer directly with the length prefix, without an intermediate array.

## Actual

One full-frame allocation and copy per frame.

## Evidence

- `src/main/java/org/openmesh/vm/transport/Codec.java:209` — `bytes.toByteArray()`.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:713` — the copy is written and discarded.

## Acceptance Criteria

- [x] The network path writes the encoder buffer directly; `encode` stays available for tests.
- [x] `CodecTest` round-trips and `Codec.MAX_BYTES` enforcement stay green.
- [x] The project's build and test suite pass.

## Fix

## Fix

`Codec.writeFrame(DataOutputStream, WireMessage)` encodes into the thread-local buffer and writes the length prefix plus the buffer directly (`ByteArrayOutputStream.writeTo`), without `toByteArray`. `TcpTransport.Session.write` uses it. `Codec.encode` remains for tests and callers that need an array. Test: `CodecTest.writeFrameProducesTheSameBytesAsEncode`.

Verification: `.\mvnw.cmd test`.
