---
id: BUG-074
title: "Drain ignores reserved-but-unregistered connections"
loop: production-readiness
category: bug
severity: high
status: fixed
tier: 1
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java:78", "src/main/java/org/openmesh/vm/socket/SocketServer.java:150"]
owner_action: false
created: 2026-12-01
---

## Description

`tryReserve()` bumps a counter, but the connection enters the `live` set only later, on its own
thread. `awaitEmpty` watches the `live` set, so a socket accepted and reserved just before `stop()`
is invisible to the drain: `stop` reports `finished=true, cut=0` while its handler is starting.

## Why It Matters

Verified by repro (`ReproDrainEscape.java`): 24 concurrent connects then `stop(ZERO)`, repeated;
1 of 100 rounds returned `finished=true, cut=0` with a handler running and `stuck=1`. The class
javadoc and design §7.8 claim the opposite ("a connection cannot slip past a drain snapshot").
`DrainResult.finished` is therefore unusable as a shutdown-safety signal, and the allocator
use-after-free of BUG-073 applies.

## Detection / Reproduction

`ConnectionRegistry.java:78` waits on `live`; `SocketServer.java:150` adds after the thread starts.
Repro: `%TEMP%\opencode\repro\ReproDrainEscape.java`.

## Expected

A reservation counts as live from the moment of accept; the drain waits for both.

## Actual

Reservations are invisible until registration, so the drain can declare victory early.

## Acceptance Criteria

- [x] Drain accounts for outstanding reservations (register under the reservation lock, or drain `active`).
- [x] 100-round connect/stop loop never yields `finished && stuck > 0`.
- [x] Full suite green.

## Fix

`ConnectionRegistry.awaitEmpty` now waits for pending reservations (`active > 0`), not only the live
set, and `addIfAccepting` refuses a connection whose reserve happened before `stop` began; `serve`
closes it with `DRAIN_TIMEOUT` instead of running the handler.

Tests: `ConnectionRegistryTest.awaitEmptyDoesNotIgnoreReservationsThatAreNotLiveYet`,
`ConnectionRegistryTest.aReservationCannotBecomeLiveAfterStopAccepting`.

Verification: `.\mvnw.cmd -B test` -> 358 tests, 0 failures.