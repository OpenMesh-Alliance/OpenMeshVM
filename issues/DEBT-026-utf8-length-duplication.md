---
id: DEBT-026
title: "Share the UTF-8 length walk between Message and the node"
category: debt
severity: low
status: fixed
labels: [duplication, codec, sizing]
files:
  - "src/main/java/org/openmesh/vm/api/Message.java:56"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:776"
created: 2026-12-01
---

## Description

`utf8Length` is implemented twice with identical code: once in `Message` for the sender budget and once in `OpenMeshNode` for the `STATE_SYNC` size guard. If one changes (for example surrogate handling), the byte budget and the frame-limit check disagree.

## Evidence

- `src/main/java/org/openmesh/vm/api/Message.java:56` — first copy.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:776` — second copy.

## Acceptance Criteria

- [x] One shared helper is used by both call sites.
- [x] `StateSyncSizeTest` and `SenderMetadataBoundTest` stay green.

## Fix

## Fix

`org.openmesh.vm.api.Utf8.encodedLength` is the single UTF-8 measurement, used by `Message`'s sender budget and by `OpenMeshNode`'s state-sync sizing/tell frame check. Test: `Utf8Test`; `StateSyncSizeTest` and `SenderMetadataBoundTest` stay green.
