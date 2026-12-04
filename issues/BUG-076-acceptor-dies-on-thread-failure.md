---
id: BUG-076
title: "A thread-creation failure permanently kills the acceptor"
loop: production-readiness
category: bug
severity: high
status: fixed
tier: 1
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/Acceptor.java:44"]
owner_action: false
created: 2026-12-01
---

## Description

`server.handleAccepted(accepted)` is called outside the accept loop's `try`. Once the thread budget
is exhausted (which BUG-072 makes reachable), `Thread.start` throws `OutOfMemoryError`, the
exception escapes `run()`, the acceptor thread dies, and nothing restarts it or changes `status`.
The accepted socket is not closed either.

## Why It Matters

A single resource spike permanently disables acceptance for the process lifetime while the server
still reports `RUNNING` and the port still listens. With the default single acceptor, the node goes
deaf with no event and no log.

## Detection / Reproduction

`Acceptor.java:44`. Flood past the thread budget, then connect: the socket is never served,
`status()` is `RUNNING`, no `acceptFailed` is emitted.

## Expected

A failure to hand off one socket closes that socket, emits `acceptFailed`, and leaves the acceptor
looping.

## Actual

The acceptor dies silently and the socket leaks.

## Acceptance Criteria

- [x] The handoff is inside a `try` that closes the socket and emits `acceptFailed`.
- [x] A dead acceptor is visible (status change or event), never silent.
- [x] Test: a handoff that throws keeps the acceptor serving the next connection.
- [x] Full suite green.

## Fix

`Acceptor` wraps the handoff in `try/catch (RuntimeException | Error)`: the socket is closed and
`acceptFailed` is emitted, then the loop keeps accepting. `SocketServer.handleAccepted` also
releases a reservation when starting the connection thread fails, so a refused handoff cannot leak
a slot.

Test: `AcceptorHandoffFailureTest.aFailedHandoffDoesNotKillTheAcceptor`.

Verification: `.\mvnw.cmd -B test` -> 360 tests, 0 failures.