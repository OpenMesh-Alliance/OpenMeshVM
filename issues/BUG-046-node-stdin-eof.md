---
id: BUG-046
title: "Keep the shipped node alive without stdin and shut down gracefully on SIGTERM"
category: bug
severity: high
status: fixed
labels: [cli, lifecycle, deployment, graceful-shutdown]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:47"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:53"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:480"
created: 2026-12-01
---

## Description

`NodeMain` ties the node lifetime to `reader.readLine()`. With stdin at `/dev/null` (systemd,
Docker without `-i`, many launchers) the loop ends immediately and the process exits with code 0
after printing `READY`. There is no shutdown hook, so SIGTERM does not run `node.close()` and no
`LEAVE` is sent; peers treat the node as a crash.

## Reproduction

1. `$null | java -jar target/openmesh-vm-*.jar --id a --port 0 --peers b@127.0.0.1:7002`
2. The process prints `READY a <port>` and exits within about a second.
3. Send SIGTERM to a node started with an open stdin; no graceful `LEAVE` path runs.

## Expected

With stdin closed the node keeps serving until signalled. SIGTERM runs the graceful shutdown
(`node.close()` / `LEAVE`).

## Actual

stdin EOF exits the process; SIGTERM bypasses the graceful path.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:47` — loop ends on EOF.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:53` — `node.close()` only in `finally`.
- No `Runtime.addShutdownHook` in `src/`.

## Acceptance Criteria

- [ ] A node with stdin closed stays up and serves commands/health until signalled.
- [ ] A process test sends SIGTERM and observes a graceful `LEAVE`/shutdown.
- [ ] The project's build and test suite pass.

## Fix

`NodeMain` now keeps the node running after stdin EOF and registers a shutdown hook that calls
`node.close()` (so SIGTERM sends `LEAVE`). `STOP` still exits normally. Added
`NodeMainLifetimeTest.stdinEofDoesNotStopTheNode`.

Verification: `.\mvnw.cmd test` → 122 tests, 0 failures.
