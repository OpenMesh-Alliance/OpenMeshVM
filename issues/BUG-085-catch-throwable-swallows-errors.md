---
id: BUG-085
title: "serve() catches Throwable, so Errors are classified as handler failures"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:158"]
owner_action: false
created: 2026-12-01
---

## Description

The handler call is wrapped in `catch (Throwable failure)`. An `Error`, including
`VirtualMachineError` and `OutOfMemoryError`, is classified as `HANDLER_FAILED` and swallowed instead
of propagating.

## Why It Matters

A VM-level failure is reported as an application bug and the JVM keeps running in an undefined
state. `IOException`/`RuntimeException` are the intended contracts.

## Detection / Reproduction

`SocketServer.java:157-162`; throw an `AssertionError` from a handler and observe
`closed(HANDLER_FAILED, AssertionError)`.

## Expected

Errors propagate; only `Exception` is classified and reported.

## Acceptance Criteria

- [x] The handler call catches `Exception`, not `Throwable`.
- [x] Test: an `Error` from the handler is not swallowed.
- [x] Full suite green.

## Fix

`serve` catches `Exception`, not `Throwable`: an `Error` from a handler propagates instead of being
classified as `HANDLER_FAILED`; `IOException`/`RuntimeException` still get a close reason.

Test: `HandlerErrorTest.anErrorFromTheHandlerIsNotReportedAsHandlerFailure`.

Verification: `.\mvnw.cmd -B test` -> 375 tests, 0 failures.