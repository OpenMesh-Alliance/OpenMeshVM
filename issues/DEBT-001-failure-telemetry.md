---
id: DEBT-001
title: "Make failure telemetry visible and keep actor stack traces"
category: debt
severity: high
status: fixed
labels: [observability, logging]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:382"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:405"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:529"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:838"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:224"
created: 2026-11-30
---

## Description

Operational failure signals are logged at `DEBUG`, which the default JUL configuration suppresses: unknown-actor drops, expired tells, send failures, discarded syncs, executor rejections, and connection endings. Actor exceptions are logged without the throwable, so the stack trace is lost. There is no metrics surface to compensate.

## Reproduction

1. Start a node with no `logging.properties` (the repository has none).
2. Send a message to an unknown actor, let a tell retry expire, and make behavior throw.
3. Observe no output for the first two and a one-line actor error without a stack trace.

Observed actor log:

```
SCHWERWIEGEND: actor boom-1 failed on message 537401: java.lang.IllegalStateException: boom
```

## Expected

Dropped messages and failed sends are visible at `WARN` (or via counters), and actor failures include actor id, message id, and the throwable stack trace.

## Actual

All data-path failure logs are `DEBUG`; the actor log concatenates `e` and never passes it as a throwable.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:382` — unknown-actor drop at `DEBUG`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:405` — expired retry removed silently.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:529` — discarded sync not logged.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:838` — send failure at `DEBUG`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:224` — actor error loses the throwable.

## Acceptance Criteria

- [ ] Unknown-actor drops, expired tells, send failures, and discarded snapshots emit `WARN` or increment a counter with actor/message identifiers.
- [ ] Actor failures log the throwable (stack trace) plus actor and message id.
- [ ] A test captures the actor error log and asserts the throwable is present.
- [ ] Full suite passes.

## Fix

Unknown-actor drops, expired tell retries, executor rejections, discarded stale syncs, non-heartbeat send failures, and protocol errors now log at `WARN` with actor/message identifiers. Heartbeat send failures stay at `DEBUG` to avoid per-tick noise. Actor failures pass the throwable to the logger, preserving the stack trace, and include message id and sender.

Test: `FailureTelemetryTest.actorFailuresKeepTheThrowableAndDropsAreWarnings`. Verification: `.\mvnw.cmd test` (42 tests, 0 failures).
