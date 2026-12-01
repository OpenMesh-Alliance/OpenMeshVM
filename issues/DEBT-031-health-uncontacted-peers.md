---
id: DEBT-031
title: "Expose configured-but-uncontacted peers in health and STATUS"
category: debt
severity: medium
status: open
labels: [observability, health, membership]
files:
  - "src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:463"
created: 2026-12-01
---

## Description

`NodeHealth` reports `peers`, `alivePeers`, `deadPeers`, and dead ids, but not configured peers
that have never been contacted. A node with a closed peer reports `peers=1, alive=0, dead=0`, so a
naive health check sees no dead peers and the missing peer is invisible.

## Reproduction

Start a node with a peer on a closed port; `STATUS` shows `peers=1 alive=0 dead=0`.

## Expected

Health/`STATUS` expose the uncontacted peer ids or count.

## Actual

Uncontacted peers are omitted.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12` — no uncontacted field.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:463` — counts alive/dead only.
- `contacted` is tracked but not exposed.

## Acceptance Criteria

- [ ] Health/`STATUS` report uncontacted peers; a test uses an unreachable configured peer.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
