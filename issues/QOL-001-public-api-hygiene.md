---
id: QOL-001
title: "Make the public embedding API consistent and documented"
category: qol
severity: low
status: fixed
labels: [api, ergonomics, javadoc]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:137"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:279"
  - "src/main/java/org/openmesh/vm/transport/Transport.java:16"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:49"
  - "src/main/java/org/openmesh/vm/api/Message.java:30"
created: 2026-11-30
---

## Description

`createActor` takes a raw `String` and a boolean while every other method takes `ActorId`, so ids can enter without validation and call sites read poorly. Several public members have no caller (`Transport.broadcast`/`connectedPeers` in the runtime, `peerIds`/`isAlive` outside diagnostics, `Directory.size`, `OffHeapAllocator.blockSize`, `Message.size`, some `ActorCell` accessors). The spec requires Javadoc for the public API, but most `OpenMeshNode` and `Builder` methods have none.

## Reproduction

n/a — static finding. Call `createActor("x", "counter", true)` and compare with `tell(ActorId.of("x"), ...)`; inspect the public methods listed in the evidence.

## Expected

An `ActorId`-based `createActor` overload (String delegates to it), a deliberately small public surface, and Javadoc covering preconditions, blocking/async behavior, and thrown cases.

## Actual

Mixed id types, accidental public API, and missing Javadoc.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:137` — raw-String create.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:279` — undocumented public diagnostics.
- `src/main/java/org/openmesh/vm/transport/Transport.java:16` — public methods with no runtime caller.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:49` — unused `size`.
- `src/main/java/org/openmesh/vm/api/Message.java:30` — unused `size`.
- `docs/specs/SPEC-openmesh-vm.md:227` — Javadoc requirement.

## Acceptance Criteria

- [ ] `createActor(ActorId, ...)` exists and is used by the CLI/tests; the String overload delegates.
- [ ] Unused public methods are removed or made package-private, or documented as intentional API.
- [ ] Every public `OpenMeshNode`/`Builder` method has Javadoc with preconditions and exceptions.
- [ ] Full suite passes.

## Fix

Added `createActor(ActorId, ...)`; the `String` overload delegates and `NodeMain` uses the typed form. Removed unused public members (`Transport.broadcast`, `Transport.connectedPeers`, `OpenMeshNode.peerIds`, `Message.size`, unused `ActorCell` accessors), keeping diagnostics that are genuinely used. Every public `OpenMeshNode` and `Builder` method now has Javadoc covering preconditions, blocking behavior, and exceptions.

Verification: `.\mvnw.cmd test` (59 tests, 0 failures).
