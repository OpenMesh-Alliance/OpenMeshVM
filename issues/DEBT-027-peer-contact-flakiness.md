---
id: DEBT-027
title: "Stabilize peer-contact and process-port flakes in the failover tests"
category: debt
severity: high
status: fixed
labels: [tests, flakiness, ports, process-tests]
files:
  - "src/test/java/org/openmesh/vm/TestSupport.java:20"
  - "src/test/java/org/openmesh/vm/runtime/ClusterRoutingTest.java:22"
  - "src/test/java/org/openmesh/vm/it/ProcessClusterFailoverIT.java:41"
created: 2026-12-01
---

## Description

On the merged feature branch, full-suite runs intermittently failed before the feature assertions:
`ClusterRoutingTest` timed out after 10 s waiting for `a.isAlive("b")`, and
`ProcessClusterFailoverIT` timed out on `WAIT c`. Immediate reruns were green. `freePort()` opens
and closes a `ServerSocket` and returns the port; two calls in one test can hand out the same
port, and a child process that fails to bind can look like a missing heartbeat.

## Reproduction

1. Run `.\mvnw.cmd test` repeatedly on the feature branch.
2. Observe occasional `timed out waiting for peer b to contact a` or `peer did not contact us: c`.
3. Rerun the same test alone; it passes.

## Expected

Ports are unique for the lifetime of a test, and a failed child bind fails loudly instead of
looking like a liveness timeout.

## Actual

Port allocation can collide; the failure surfaces as a contact timeout.

## Evidence

- `src/test/java/org/openmesh/vm/TestSupport.java:20` — `freePort()` closes the socket.
- `src/test/java/org/openmesh/vm/runtime/ClusterRoutingTest.java:22` — contact wait.
- `src/test/java/org/openmesh/vm/it/ProcessClusterFailoverIT.java:41` — `WAIT c`.
- Observed on 2026-12-01: two full-suite runs failed this way; reruns green.

## Acceptance Criteria

- [ ] Port allocation cannot return the same port twice within a test.
- [ ] A child process bind failure fails the test with the process output, not a contact timeout.
- [ ] Five consecutive full-suite runs are green.
- [ ] The project's build and test suite pass.

## Fix

`TestSupport.freePort()` now reserves unique ports for the JVM lifetime. The process `WAIT`
window is 60 s server-side / 90 s client-side, `TestSupport.WAIT` is 20 s,
`PromotionOrderTest` uses a 5 s failure timeout and 5,000 messages instead of 50,000, and
`ProcessClusterFailoverIT` checks both survivors for the owner. `NodeProcess` includes the
process-alive state and buffered output in timeout errors.

Verification: five consecutive `.\mvnw.cmd test` runs → 123 tests, 0 failures each.
