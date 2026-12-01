---
id: QOL-007
title: "Stop promising immutability that payloadDirect cannot keep"
category: qol
severity: low
status: fixed
labels: [api, contract, message]
files:
  - "src/main/java/org/openmesh/vm/api/Message.java:10"
  - "src/main/java/org/openmesh/vm/api/Message.java:70"
created: 2026-12-01
---

## Description

The class Javadoc says actor code cannot mutate the runtime's mailbox copy, but `payloadDirect()` is public and returns the internal array, and it is used by the codec and node. Any caller can mutate a message that a concurrent snapshot or replica still references, contradicting the stated guarantee.

## Evidence

- `src/main/java/org/openmesh/vm/api/Message.java:10` — immutability claim.
- `src/main/java/org/openmesh/vm/api/Message.java:70` — public direct-array accessor documented only informally as internal.

## Acceptance Criteria

- [x] The class contract is corrected (internal fast path explicitly unsafe) or the method is no longer reachable from the public API.
- [x] A test asserts that public `payload()` access cannot alter a retained message.
- [x] No behavior change for the runtime.

## Fix

## Fix

`org.openmesh.vm.api.Utf8.encodedLength` is the single UTF-8 measurement, used by `Message`'s sender budget and by `OpenMeshNode`'s state-sync sizing/tell frame check. Test: `Utf8Test`; `StateSyncSizeTest` and `SenderMetadataBoundTest` stay green.

## Fix (QOL-007)

`Message`'s class contract now states that `payload()` is the safe defensive copy and that `payloadDirect()` is an internal fast path whose caller must not mutate or retain the array; the misleading "actor code cannot mutate" claim is gone. `SenderMetadataBoundTest.adoptingAPayloadAvoidsASecondCopy` asserts the defensive-copy behaviour.
