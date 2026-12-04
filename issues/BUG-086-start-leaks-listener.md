---
id: BUG-086
title: "start() leaks the bound listener when acceptors fail to start"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:56", "src/main/java/org/openmesh/vm/socket/Admission.java:30"]
owner_action: false
created: 2026-12-01
---

## Description

`SocketServer.start` binds the listener and then calls `startAcceptors()`. If thread creation throws,
the exception escapes and the bound `ServerSocket` is never closed, so the port stays bound.
Separately, `Admission` leaks both the socket and its reservation if `startConnection` throws.

## Why It Matters

A failed start leaves a phantom listening port that the next start cannot bind, and a failed handoff
loses a slot permanently. Both are the same failure class as BUG-072/BUG-076.

## Detection / Reproduction

`SocketServer.java:44-60` (no try around `startAcceptors`); `Admission.java:29-31` (no try).

## Expected

Every failure path closes the socket and releases the reservation.

## Acceptance Criteria

- [x] `start` closes the listener and throws `SocketServerException` when acceptors cannot start.
- [x] `Admission` releases and closes when handoff throws.
- [x] Full suite green.

## Fix

`start()` wraps `startAcceptors()` and closes the listener (throwing `SocketServerException`) when no
acceptor can start. `Admission` wraps the handoff: a failing `startConnection` closes the socket and
releases the reservation via `SocketServer.releaseReservation`.

Test: `AdmissionHandoffFailureTest.aFailedHandoffFromTheAdmissionThreadReleasesTheSlot`.
The acceptor-start failure itself cannot be forced without an injectable thread factory; that branch
is guard-only.

Verification: `.\mvnw.cmd -B test` -> 376 tests, 0 failures.