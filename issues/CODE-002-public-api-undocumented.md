---
id: CODE-002
title: "Public API configuration and ActorState primitives are undocumented"
loop: open-source-readiness
category: code
severity: medium
status: fixed
tier: 2
labels: [openmeshvm]
files: ["src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2764-2901", "src/main/java/org/openmesh/vm/api/ActorState.java:17-63", "src/main/java/org/openmesh/vm/api/ActorContext.java:14", "README.md:81-121"]
owner_action: false
created: 2026-12-01
---

## Description

The builder exposes 19 public options (`stateCapacity`, `maxMailboxSize`,
`maxMailboxBytes`, `maxInboundQueue`, `maxPendingTells`, `maxFlushWaiters`,
`maxMoves`, `maxReplicas`, timing intervals, and more) with no documented names,
units, or defaults. `ActorState` exposes `capacity`, `usedBytes`, and the typed
read/write methods with almost no Javadoc, and it plus `ActorContext` have public
constructors that are runtime internals.

## Why It Matters for Open Source

Embedders must read the source to size state, mailboxes, and timeouts before a first
deployment, which is exactly the configuration they need. Public constructors on
`ActorState`/`ActorContext` also become compatibility obligations the project never
intended.

## Detection / Reproduction

1. `Select-String -Path src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java -Pattern 'public Builder [a-zA-Z]+\\('` counts 19.
2. `Select-String -Path docs/specs/SPEC-openmesh-vm.md,README.md -Pattern 'stateCapacity|maxMailbox|maxFlushWaiters'` returns nothing.
3. `Select-String -Path src/main/java/org/openmesh/vm/api/ActorState.java -Pattern '^\\s*/\\*\\*'` counts 4 Javadoc blocks for 16 public members.
4. `ActorState.java:17` and `ActorContext.java:14` declare public constructors.

## Expected

A configuration table covering every public builder option (unit, default, effect),
Javadoc on the `ActorState` and `ActorContext` members an actor author calls, and
internal constructors not exposed as API.

## Actual

The settings and primitives are discoverable only by reading implementation code.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java` - 19 public builder methods.
- `src/main/java/org/openmesh/vm/api/ActorState.java:21-63` - undocumented public members.
- `src/main/java/org/openmesh/vm/api/ActorContext.java:14` - public constructor taking a sender callback.
- `docs/specs/SPEC-openmesh-vm.md:249` - the project's own rule, "Public API gets Javadoc".

## Acceptance Criteria

- [x] A configuration table in the README or a linked doc covers every public builder method with name, unit, default, and effect.
- [x] Every public `ActorState`/`ActorContext` member documents its contract, bounds behavior, and thrown cases.
- [x] The `ActorContext` sender constructor is package-private or marked internal.
- [x] The build and test suite pass.

## Fix

The README now has a configuration table covering every public builder option with unit, default,
and effect. `ActorState`'s public members document their contract, byte order, bounds exceptions, and
used-region behavior; `ActorContext`'s constructor is marked runtime-internal (it stays public only
because the runtime lives in another package).

Verification: `.\mvnw.cmd -B clean test` -> 387 tests, 0 failures.
