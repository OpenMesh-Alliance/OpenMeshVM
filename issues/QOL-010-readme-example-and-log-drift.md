---
id: QOL-010
title: "README echo example is not a working echo server and the plan log drifted"
loop: production-readiness
category: qol
severity: low
status: open
tier: 2
labels: [openmeshvm, docs]
files: ["README.md:130", "tasks/plan.md:102"]
owner_action: false
created: 2026-12-01
---

## Description

The README socket example calls `connection.out().write(connection.in().read())`, which writes `0xFF`
when `read()` returns `-1`, and the `try`-with-resources closes the server immediately after printing
the port. The design's success criterion is that a second party can start a *working* echo server
from the README.

`tasks/plan.md` also records 338 tests and `TcpTransport.java 901 -> 896`; the branch review measured
353 tests and 833 -> 827 lines (the base commit differs), so the log no longer matches any measurement
anyone can reproduce.

## Why It Matters

The first thing a new consumer runs does not work, and the verification log — which exists to be
trustworthy — carries numbers nobody can reproduce.

## Detection / Reproduction

Read `README.md:120-140` and `tasks/plan.md:102-110`; run the snippet.

## Expected

A runnable echo server and a verification entry with reproducible numbers.

## Acceptance Criteria

- [ ] The README example reads a byte, answers only when it is not `-1`, and keeps the server open.
- [ ] `tasks/plan.md` records the measured suite count and line counts of this branch.
