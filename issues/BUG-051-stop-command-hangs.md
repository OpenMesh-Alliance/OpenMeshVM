---
id: BUG-051
title: "Make STOP and QUIT exit the node instead of waiting for a signal"
category: bug
severity: medium
status: fixed
labels: [cli, lifecycle, regression]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:47"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:59"
created: 2026-12-01
---

## Description

After BUG-046 added a wait for SIGTERM after stdin EOF, the `STOP`/`QUIT` path also fell into
that wait: `handle` returned false, the read loop broke, and `stopped.await()` blocked until a
signal. The documented shutdown command therefore hung and never ran the graceful `close()`/`LEAVE`
path.

## Reproduction

```
"STOP" | java -cp target/classes org.openmesh.vm.cli.NodeMain --id a --port 0
```

The process printed `READY` and stayed alive until killed.

## Expected

`STOP` and `QUIT` close the node and exit with code 0; stdin EOF still waits for a signal.

## Actual

`STOP` waited for the shutdown hook indefinitely.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:47` — read loop.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:59` — unconditional `stopped.await()`.
- Observed: process alive four seconds after `STOP`.

## Acceptance Criteria

- [x] `STOP` exits the process and runs `node.close()` once.
- [x] `QUIT` follows the same path.
- [x] Stdin EOF still keeps the node alive.
- [x] The project's build and test suite pass.

## Fix

The read loop now tracks whether it was stopped by a command; only EOF waits on the signal latch.
`STOP` falls through to `finally`, which closes the node and releases the latch. Added
`NodeMainLifetimeTest.stopCommandExitsTheNode`.

Verification: `.\mvnw.cmd test` → 130 tests, 0 failures.
