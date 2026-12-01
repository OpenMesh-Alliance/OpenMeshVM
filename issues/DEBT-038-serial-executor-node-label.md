---
id: DEBT-038
title: "Name the local node in inbound task failures"
category: debt
severity: low
status: fixed
labels: [observability, logging]
created: 2026-12-01
---

## Description

`SerialExecutor`'s last-resort ERROR record used `data:<peer>` / `control:<peer>` as the whole label, so a local handler failure was attributed to the remote peer only.

## Fix

The prefix is `[selfId] data:<peer>` / `[selfId] control:<peer>`.

Verification: `.\mvnw.cmd test`.
