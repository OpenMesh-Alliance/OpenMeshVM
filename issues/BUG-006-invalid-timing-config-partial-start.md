---
id: BUG-006
title: "Validate timer configuration before binding the port"
category: bug
severity: medium
status: fixed
labels: [configuration, lifecycle, failure-detection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:968"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:116"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:129"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:126"
created: 2026-11-30
---

## Description

The builder accepts null, zero, and negative durations without validation. `start()` binds the transport and sets `started = true` before scheduling the timers; a zero period throws from `scheduleAtFixedRate`, leaving a bound port and a node that still accepts `createActor`/`tell` but never heartbeats or replicates.

## Reproduction

```java
OpenMeshNode node = OpenMeshNode.builder("cfg-repro", 0)
        .actorType("counter", CounterActor::new)
        .heartbeatInterval(Duration.ZERO)
        .build();
node.start();          // throws
node.port();           // still returns a bound port
node.tell(...);        // succeeds
```

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\prl\ReproTiming.java`.

## Expected

Builder setters reject null/zero/negative values before any resource is bound. If startup fails after binding, the transport is closed and the node reports not running.

## Actual

Observed:

```
start threw: java.lang.IllegalArgumentException: null
port after failed start: 62067
tell after failed start succeeded
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:968` — `heartbeatInterval` setter stores without validation (same for the other three).
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:116` — `start()` sets `started = true`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:129` — scheduling happens after the flag and bind, so a throw leaves a partial node.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:126` — CLI parses unrestricted integers for the timeouts.

## Acceptance Criteria

- [ ] All four duration setters reject null, zero, and negative values before `transport.start()`.
- [ ] A failed post-bind start closes the transport and leaves the node not running.
- [ ] Tests cover invalid configuration and failed-start cleanup.
- [ ] Full suite passes.

## Fix

All four duration setters reject null, zero, and negative values, and `build()` rejects a `failureTimeout` that is not greater than the heartbeat interval. `start()` no longer flips `started` before scheduling: the flag is set only after all timers are registered, and any scheduling failure closes the transport and shuts the timers down before rethrowing, so no port stays bound.

Tests: `TimingConfigTest.rejectsInvalidDurationsBeforeAnythingIsBound`, `aValidConfigurationStillStarts`. Verification: `.\mvnw.cmd test` (45 tests, 0 failures).
