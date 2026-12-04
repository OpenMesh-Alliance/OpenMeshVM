---
id: BUG-078
title: "connectionThreads add-after-start leaks dead threads"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:129", "src/main/java/org/openmesh/vm/socket/SocketServer.java:172"]
owner_action: false
created: 2026-12-01
---

## Description

The connection body is started and the thread is only added to `connectionThreads` afterwards. If the
handler returns before the parent executes `add`, the body's `remove(Thread.currentThread())` runs
first and `add` then inserts a finished thread that is never removed.

## Why It Matters

The set grows by one dead `Thread` per fast connection for the JVM's lifetime; every `stop`
iterates and joins all of them, so shutdown slows down with lifetime connection count. A handler
that returns immediately plus connect/close churn reproduces it.

## Detection / Reproduction

`SocketServer.java:124-129` (start then add) versus `:172` (remove in the body).

## Expected

A terminating connection never leaves an entry behind.

## Actual

Dead threads accumulate in the set.

## Acceptance Criteria

- [x] The thread is registered before it can run its body, or removal is guaranteed regardless of order.
- [x] Test: 1,000 immediate-return connections leave `connectionThreads` empty.
- [x] Full suite green.

## Fix

The connection thread is built with `unstarted`, registered in `connectionThreads`, and only then
started; a failed start unregisters it. A terminating body therefore always finds and removes its
own entry. The 1,000-connection regression test also passes on the old order on this host (the
window is too narrow to hit reliably), so the test is the guard; the fix is the ordering itself.

Test: `ConnectionThreadLeakTest.immediateReturnConnectionsLeaveNoThreadEntry`.

Verification: `.\mvnw.cmd -B test` -> 362 tests, 0 failures.