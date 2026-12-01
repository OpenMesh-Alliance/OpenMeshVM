---
id: QOL-008
title: "Use one --log-level list in every usage line"
category: qol
severity: low
status: fixed
labels: [cli, docs]
created: 2026-12-01
---

## Description

The missing-`--id`/`--port` error printed `INFO|DEBUG` while the main usage, README and SPEC listed `INFO|DEBUG|WARN|ERROR`.

## Fix

Both usage strings list all four levels; `NodeOptionErrorIT` asserts it.

Verification: `.\mvnw.cmd test`.
