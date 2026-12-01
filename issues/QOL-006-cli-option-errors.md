---
id: QOL-006
title: "Report invalid CLI option values as usage errors instead of stack traces"
category: qol
severity: low
status: fixed
labels: [cli, usability, errors]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:226"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:182"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:240"
created: 2026-12-01
---

## Description

Invalid option values escape `main` as raw Java exceptions: `--port abc` throws `NumberFormatException`, `--log-level VERBOSE` throws `IllegalArgumentException: Bad level`, and a malformed `--peers` entry throws `bad peer: nonsense`. QOL-003 fixed stdin arity only.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:226` — unguarded `Integer.parseInt`.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:182` — unguarded `Level.parse`.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:240` — unguarded peer parse.

## Acceptance Criteria

- [x] An invalid option value prints one actionable usage line to stderr and exits non-zero.
- [x] A CLI test covers `--port abc`, `--log-level VERBOSE`, and a malformed `--peers` entry.

## Fix

## Fix

`NodeMain.main` catches option-parsing failures, prints one `ERR <message>` line plus the usage line to stderr, and exits with status 2. `NodeOptionErrorIT` covers `--port abc`, `--log-level VERBOSE`, and a malformed `--peers` entry, asserting no stack trace.

Verification: `.\mvnw.cmd test`.

## Regression (2026-12-01, final scan)

Only `Options.parse` was wrapped. `OpenMeshNode.builder(...)`, `build()`, and `start()` still threw raw stack traces: `--port 70000`, `--failure-timeout-ms 100`, `--call-timeout-ms 0`, and an occupied port each exited 1 with a Java trace instead of the `ERR`/usage contract.

## Fix (2026-12-01, final scan)

The builder configuration and `start()` are inside the same handler, so configuration and bind failures print one `ERR <message>` plus the usage line and exit 2. `NodeOptionErrorIT.invalidConfigurationValuesAlsoExitWithAUsageError` covers an out-of-range port, a timeout below the heartbeat interval, and a zero call timeout, asserting no stack trace.

Verification: `.\mvnw.cmd test`.
