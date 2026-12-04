---
id: SEC-030
title: "No total handshake budget lets a slow sender hold inbound slots"
loop: production-readiness
category: bug
severity: high
status: fixed
tier: 1
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:375", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:536"]
owner_action: false
created: 2026-12-01
---

## Description

`SO_TIMEOUT` is 5 s per `read()` call and `readFrame` reads byte-wise, so a peer that sends one byte
every ~4.9 s keeps a handshake slot for up to 4,096 x 5 s (~5.7 h). The membership check happens only
after the frame is read, so the socket is unauthenticated the whole time.

## Why It Matters

Slowloris with near-zero bandwidth reproduces the "one host occupies the inbound table" denial of
service without any connection churn, which makes it much harder to detect than a flood.

## Detection / Reproduction

`TcpTransport.java:375` sets the timeout; `:536-559` loops per read. Dribble one byte per 4 s on a
fresh connection and watch `activeConnections` never drop.

## Expected

A wall-clock deadline covers the whole handshake, closed with a distinct reason.

## Actual

Only per-read timeouts exist; total time is unbounded.

## Acceptance Criteria

- [x] The handshake enforces a total deadline (or a minimum-bytes-per-interval rule).
- [x] Test: a dribbling peer is closed within the budget.
- [x] Full suite green.

## Fix

`TcpTransport.readFrame` takes an optional wall-clock deadline and checks it before the length and
before every payload read; the handshake passes one deadline of `HANDSHAKE_TIMEOUT_MS` for the whole
frame, so a dribbling peer is cut instead of holding a slot for hours. The read loop keeps the
unbounded overload.

Test: `HandshakeDeadlineTest.aDribblingPeerHitsTheTotalDeadline`.

Verification: `.\mvnw.cmd -B test` -> 356 tests, 0 failures.