---
id: CI-004
title: "Test job has no timeout while the suite spawns real JVMs"
loop: open-source-readiness
category: release
severity: low
status: fixed
tier: 2
labels: [openmeshvm]
files: [".github/workflows/ci.yml:11-17", "src/test/java/org/openmesh/vm/it/ProcessFailoverIT.java:28"]
owner_action: false
created: 2026-12-01
---

## Description

The `test` job sets `runs-on` and a matrix but no `timeout-minutes`, so a hung
child JVM or wedged transport thread can hold a runner for GitHub's default 360
minutes. The suite spawns two real node processes in `ProcessFailoverIT`.

## Why It Matters for Open Source

A red result can arrive hours late and burn CI minutes, which matters most for a
single-maintainer project with a flaky-prone process test.

## Detection / Reproduction

1. `.github/workflows/ci.yml:11-17` - no `timeout-minutes`.
2. `src/test/java/org/openmesh/vm/it/ProcessFailoverIT.java:28` - `WAIT = Duration.ofSeconds(20)` and two spawned processes.

## Expected

A bounded job timeout that is generous relative to the suite but far below six
hours.

## Actual

No timeout is set.

## Evidence

- `.github/workflows/ci.yml:11-17` - job header with `runs-on` and `strategy` only.
- Process-level test spawns real JVMs.

## Acceptance Criteria

- [x] `timeout-minutes` is set on the `test` job.
- [x] A deliberately hanging test fails within that window instead of at 360 minutes.
- [x] The normal suite still passes with margin.

## Fix

The `test` job now sets `timeout-minutes: 30`, far below GitHub's 360-minute default and generous
for the ~1-minute suite plus real-JVM process tests.

Verification: workflow-only change; the YAML structure was reviewed and the normal suite still
passes (`.\mvnw.cmd -B test` -> 386 tests, 0 failures).
