---
id: BUG-081
title: "listenerBound is a documented event with no producer"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/ServerEvents.java:21"]
owner_action: false
created: 2026-12-01
---

## Description

`ServerEvents.listenerBound` is declared and documented, but `SocketServer.start` and `resume` never
emit it. Nothing else emits it either.

## Why It Matters

The only event that reports the bound or rebound address never fires, including after `resume()` with
`port(0)` where the port legitimately changes. An embedder wiring it to a readiness probe or to
publish a dynamic port waits forever.

## Detection / Reproduction

`grep -r listenerBound src` matches only the interface declaration.

## Expected

One event per bind, carrying the address actually bound.

## Actual

No event, ever.

## Acceptance Criteria

- [x] `start()` and `resume()` emit `listenerBound(listenerInfo())`.
- [x] Test: one event on start, and the new port after a port-0 resume.
- [x] Full suite green.

## Fix

`start()` and `resume()` emit `listenerBound(listenerInfo())` after the listener is bound and the
acceptors run, so the event carries the address actually bound (including a new port after a
`port(0)` resume).

Test: `ListenerBoundTest.startAndResumeReportTheBoundAddress`.

Verification: `.\mvnw.cmd -B test` -> 367 tests, 0 failures.