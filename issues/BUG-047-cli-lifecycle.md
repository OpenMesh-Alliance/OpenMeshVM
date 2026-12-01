---
id: BUG-047
title: "Keep the node running after stdin EOF and handle shutdown signals"
category: bug
severity: high
status: fixed
labels: [operations, lifecycle, cli, shutdown]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:44"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:54"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:452"
created: 2026-12-01
---

## Description

`NodeMain` serves until stdin reaches EOF and exits immediately. Service managers normally provide `/dev/null` or no stdin, so the shipped jar exits within a second. There is no shutdown hook, so SIGTERM/SIGINT bypass `close()` and no `LEAVE` is sent.

## Reproduction

`"" | java -jar target/openmesh-vm-0.1.0-SNAPSHOT.jar --id a --port 7099` prints `READY` and exits 0 in under a second.

## Expected

The process serves independently of stdin and runs the graceful close path on SIGTERM/SIGINT.

## Actual

EOF stops the node; signals skip the graceful path.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:44` — read loop ends on EOF.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:54` — close only after the loop.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:452` — graceful close exists.

## Fix

`NodeMain` now reads stdin on a virtual thread and treats EOF as "no more commands", not as a stop: the main thread waits on a latch, so the JVM stays alive (all runtime threads are daemon). A shutdown hook closes the node once, which sends `LEAVE` and waits up to 300 ms for the outbound queue; `STOP`/`QUIT` release the same latch and also close gracefully.

Test: `NodeLifecycleIT.theNodeSurvivesClosedStdinAndStopsOnTermination` starts the real process with an empty stdin file, asserts it still serves after 1.5 s, and that termination exits within 5 s. README and SPEC §5 document service invocation. Verification: `.\mvnw.cmd test`.


- [x] Closed stdin does not stop a running node.
- [x] SIGTERM/SIGINT call `close()` once, send `LEAVE`, and exit within 5 s.
- [x] A process test covers closed stdin plus termination.
- [x] README/spec document service invocation.
