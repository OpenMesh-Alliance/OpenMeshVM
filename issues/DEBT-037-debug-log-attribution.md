---
id: DEBT-037
title: "Attribute operational DEBUG records to the local node"
category: debt
severity: low
status: fixed
labels: [observability, logging]
created: 2026-12-01
---

## Description

Several DEBUG records (tell drops/deferrals, connection close, unknown frame/type, shutdown skips, promotion skip) carried a peer id but not the emitting node, so a multi-node log stream could not attribute them.

## Fix

The listed `OpenMeshNode`/`TcpTransport` DEBUG records now start with `[selfId]`.

Verification: `.\mvnw.cmd test`.
