---
id: BUG-079
title: "Reader still swallows EOF and timeout, so close reasons lie"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:488"]
owner_action: false
created: 2026-12-01
---

## Description

`readLoop` still catches `EOFException | SocketTimeoutException` as a normal disconnect and returns.
The library therefore sees a handler that returned normally and reports `HANDLER_RETURNED` for every
inbound peer disconnect and every 30 s read timeout.

## Why It Matters

Design §7.2 and SPEC §3.3 say the adoption "lets `EOFException` and `SocketTimeoutException` escape …
which makes the reason truthful". `PEER_CLOSED` and `TIMEOUT` are unreachable for the only consumer,
so the first telemetry consumer will file every disconnect and timeout as a clean handler return.

## Detection / Reproduction

`TcpTransport.java:488-489`; `acceptInbound` lets the handler return normally; classification falls
through to `HANDLER_RETURNED` in `SocketServer.serve`.

## Expected

Peer EOF reports `PEER_CLOSED`; silence reports `TIMEOUT`.

## Actual

Both report `HANDLER_RETURNED`.

## Acceptance Criteria

- [x] `readLoop` rethrows those two exceptions (only `ProtocolException`/other `IOException` handled locally).
- [x] Test: peer close yields `PEER_CLOSED`; a silent peer yields `TIMEOUT`.
- [x] Full suite green.

## Fix

`readLoop` rethrows `EOFException`/`SocketTimeoutException` instead of returning normally, and
`acceptInbound` no longer wraps the reader loop in the handshake-rejection catch, so those escape
`onConnection` and `SocketServer.serve` classifies them as `PEER_CLOSED`/`TIMEOUT`. The outbound
reader (not owned by the socket layer) keeps a debug log. A test hook sets the read timeout so the
timeout path is testable.

Tests: `TcpTransportTest.peerCloseReportsPeerClosed`, `TcpTransportTest.silenceReportsTimeout`.

Verification: `.\mvnw.cmd -B test` -> 364 tests, 0 failures.