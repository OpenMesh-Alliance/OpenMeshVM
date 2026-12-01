---
id: QOL-003
title: "Validate CLI command arity and add CLI regression tests"
category: qol
severity: low
status: fixed
labels: [cli, ergonomics, tests]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:61"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:103"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:149"
created: 2026-12-01
---

## Description

Command handling indexes `parts[1]`/`parts[2]` without arity checks, ignores extra tokens, and prints the Java exception class as the error. `Options.parse` also indexes `args[++i]` without bounds checks. There is no CLI test.

## Expected

Malformed commands return a stable `ERR usage: ...` line, extra tokens are rejected, and parser/command paths have tests.

## Actual

Typos surface as `ArrayIndexOutOfBoundsException` and `CREATE x durable extra` is accepted.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:61` — unchecked `parts[1]`.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:103` — raw exception class in the error line.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:149` — unchecked option argument indexing.

## Acceptance Criteria

- [x] Malformed commands return a stable usage error.
- [x] Extra tokens are rejected.
- [x] Tests cover command arity and option parsing.

## Fix

Commands validate exact arity and emit `ERR usage: ...`; option parsing reports missing values instead of raw index errors.

Test: `NodeMainCommandTest.malformedCommandsReturnAStableUsageError`. Verification: `.\mvnw.cmd test` (113 tests, 0 failures).
