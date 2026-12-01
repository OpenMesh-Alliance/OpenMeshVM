---
id: DEBT-040
title: "Use the shared log-capture handler in the remaining tests"
category: debt
severity: low
status: fixed
labels: [tests, duplication]
created: 2026-12-01
---

## Description

`PlacementLogInjectionTest` and `HandshakeLogInjectionTest` still carried byte-identical anonymous `Handler` subclasses after DEBT-021 introduced `TestLogs.CapturingHandler`.

## Fix

Both use `TestLogs.CapturingHandler`; no anonymous `Handler` subclass remains under `src/test`.

Verification: `.\mvnw.cmd test`.
