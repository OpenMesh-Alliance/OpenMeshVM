---
id: BUG-083
title: "Read timeout is applied fail-open"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:193"]
owner_action: false
created: 2026-12-01
---

## Description

`applyReadTimeout` swallows a failing `setSoTimeout` and hands the connection to the handler anyway,
with no timeout at all. No `closed(TIMEOUT)` can ever be emitted for it.

## Why It Matters

The only control that bounds an idle unauthenticated socket silently degrades to "none", with no
observable signal, contradicting design §7.6 ("set before handoff").

## Detection / Reproduction

`SocketServer.java:193-197`; a transport whose socket rejects `setSoTimeout` keeps a silent peer
forever.

## Expected

A connection without an effective timeout is not handed off.

## Actual

It is handed off, untimed and unobservable.

## Acceptance Criteria

- [x] A failed `setSoTimeout` closes the connection with a reported reason.
- [x] Test: a socket that rejects the timeout never reaches the handler.
- [x] Full suite green.

## Fix

`applyReadTimeout` returns the failure instead of swallowing it; `serve` closes the connection with
`IO_ERROR` and never hands it to the handler when the timeout cannot be set.

Test: `ReadTimeoutFailClosedTest.aConnectionWithoutAnEffectiveTimeoutNeverReachesTheHandler`.

Verification: `.\mvnw.cmd -B test` -> 372 tests, 0 failures.