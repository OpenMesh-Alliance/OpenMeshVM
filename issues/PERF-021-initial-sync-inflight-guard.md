---
id: PERF-021
title: "Allow only one outstanding initial replica snapshot per actor"
category: performance
severity: medium
status: fixed
labels: [replication, memory, hot-path]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2120"
created: 2026-12-01
---

## Description

The paced repair path could dispatch another full snapshot every retry interval while a previous one was still blocked in `ActorCell.snapshot()` (a slow handler holds the snapshot lock). Several state+mailbox copies of up to 16 MiB + 8 MiB could be queued for one actor.

## Fix

The pump takes `ActorCell.beginSync` before dispatching and `endSync` in the task's `finally`, so at most one copy per actor is outstanding.

Verification: `.\mvnw.cmd test`.
