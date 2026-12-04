---
id: QOL-009
title: "Unused members widen the socket layer's API"
loop: production-readiness
category: qol
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:93", "src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java:55", "src/main/java/org/openmesh/vm/socket/SocketServerException.java:10"]
owner_action: false
created: 2026-12-01
---

## Description

`SocketServer.config()`, `ConnectionRegistry.isEmpty()`, the single-argument
`SocketServerException` constructor, and the boolean return of `Connection.markReason` have no
consumer. `config()` was not in the plan's produced-API list.

## Why It Matters

Each is stable-looking surface a consumer may start to depend on, and none is tested. Dead API is
also what makes a later extraction harder.

## Detection / Reproduction

`grep -rn "config()\|isEmpty()" src/main/java/org/openmesh/vm/socket` shows declarations only.

## Expected

No unused public or package members.

## Actual

Four.

## Acceptance Criteria

- [x] Each is removed or gains the caller that justifies it.
- [x] Full suite green.

## Fix

Removed the unused `SocketServer.config()`, `ConnectionRegistry.isEmpty()`, the single-argument
`SocketServerException` constructor, and the boolean return of `Connection.markReason` (now `void`).
The suite compiles without them, so nothing depended on the widened surface.

Verification: `.\mvnw.cmd -B test` -> 386 tests, 0 failures.