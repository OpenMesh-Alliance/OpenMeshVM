---
id: BUG-073
title: "stop() returns while handler threads still run"
loop: production-readiness
category: bug
severity: critical
status: fixed
tier: 1
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:276", "README.md:141", "docs/specs/SPEC-openmesh-vm.md:164"]
owner_action: false
created: 2026-12-01
---

## Description

`stop(grace)` joins each connection thread with a 100 ms bound and then returns, counting the
survivors in `stuckThreads`. The README, the spec (§3.3), the design (§7.7b) and the class javadoc
all promise the opposite: no handler thread runs after it returns.

## Why It Matters

`OpenMeshNode.shutdown` closes the off-heap allocator directly after `transport.close()`
(`OpenMeshNode.java:594-601`). A handler that does anything other than block in `read()` (node work
in the message handler, a blocked write, `onClose` doing I/O) survives the 100 ms join and touches
freed state. Shutdown time is also `grace + 100 ms x live threads`, up to ~102 s with the default
cap, all while holding `stopLock`.

## Detection / Reproduction

`SocketServer.java:276-281`. A handler that sleeps 400 ms instead of reading yields
`stuckThreads=1` and `stop` returns in ~100 ms.

## Expected

`stop` returns only when no handler thread is alive, or reports an explicit failure the caller must
handle instead of claiming `STOPPED`.

## Actual

It returns `STOPPED` with live handler threads and a count nobody reads.

## Acceptance Criteria

- [x] The join phase is bounded by one deadline derived from the caller's grace, not per thread.
- [x] A survivor is either not possible or makes `stop` report a non-quiescent result the caller logs.
- [x] Test: handler that sleeps past the grace; assert `stop` does not claim completion while it runs.
- [x] README/SPEC/design text matches the implemented contract.
- [x] Full suite green.

## Fix

`stop` joins all handler threads against one deadline derived from the grace instead of 100 ms per
thread. When a handler ignores the cut, the drain result keeps `finished=false` and reports
`stuckThreads>0`; the status then stays `STOPPING` instead of claiming `STOPPED`. README, SPEC and
design now state that contract.

Test: `QuiescentStopTest.stopReportsAHandlerThatIgnoresTheCut`.

Verification: `.\mvnw.cmd -B test` -> 355 tests, 0 failures.