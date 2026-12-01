---
id: BUG-071
title: "Reject a TRANSFER with a negative version"
category: bug
severity: medium
status: fixed
labels: [validation, migration, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1650"
created: 2026-12-01
---

## Description

`STATE_SYNC` rejects `version < 0`, but `TRANSFER` installed it. The resulting actor had `isDirty() == false` (version > lastAckedVersion), so it never replicated and `flush` timed out, while `health()` reported `unreplicated=0 lag=0`.

## Fix

The transfer validation rejects a negative version before allocating or installing a cell.

Test: `InboundStateValidationTest.aNegativeTransferVersionCreatesNoCell`.

Verification: `.\mvnw.cmd test`.
