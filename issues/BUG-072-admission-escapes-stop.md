---
id: BUG-072
title: "Admission threads escape stop() and start handlers after shutdown"
loop: production-readiness
category: bug
severity: critical
status: fixed
tier: 1
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:108", "src/main/java/org/openmesh/vm/socket/Admission.java:29"]
owner_action: false
created: 2026-12-01
---

## Description

Every over-limit socket is parked on a `Thread.ofPlatform()` that is never registered, interrupted,
or joined, and nothing checks the server state before admitting. The threads are also unbounded: a
connect flood converts 1:1 into sleeping platform threads plus open sockets for the whole retry
budget (5 s by default).

## Why It Matters

Verified by repro (`ReproAdmission.java`): with `maxConnections(1)`, one blocked connection and one
throttled connection, `stop(100ms)` returns `status=STOPPED`, then the admission thread wakes,
`tryReserve()` succeeds, and a handler starts. `OpenMeshNode.shutdown` frees the off-heap allocator
immediately after `transport.close()` (`OpenMeshNode.java:594-601`), so that handler runs against
freed memory. The leaked reservation also pins `activeConnections` so later peers are refused.

## Detection / Reproduction

`SocketServer.java:108` spawns the thread; `Admission.java:29` calls `server.tryReserve()` with no
status check; `SocketServer.java:276` joins only `connectionThreads`. Repro in
`%TEMP%\opencode\repro\ReproAdmission.java` printed a handler start after `stop()` returned.

## Expected

After `stop(grace)` returns, no admission thread exists, no handler starts, and
`activeConnections() == 0`.

## Actual

A handler starts on a `STOPPED` server; the reservation is never released.

## Acceptance Criteria

- [x] Admitting checks `STOPPING`/`STOPPED` under the same lock `stop` takes.
- [x] Concurrent admission threads are bounded and tracked; `stop` interrupts and joins them.
- [x] Test: throttle a socket across `stop()`, assert no `accepted` event and no handler afterwards.
- [x] Full suite green.

## Fix

Admission threads are tracked in `SocketServer.admissionThreads` and bounded by a `Semaphore` of
`maxConnections` permits, so a full admission queue rejects immediately instead of parking another
thread. `ConnectionRegistry.stopAccepting()` flips admission off atomically with `tryReserve`, and
`stop()` interrupts and joins every admission thread before draining; an interrupted admission
closes its socket without starting a handler.

Test: `AdmissionStopTest.stopClosesThrottledSocketsAndNeverStartsTheirHandlers`.

Verification: `.\mvnw.cmd -B test` -> 354 tests, 0 failures.
