---
id: DEBT-034
title: "Format operational logs deterministically regardless of the JVM locale"
category: debt
severity: medium
status: fixed
labels: [observability, logging, locale]
files:
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:189"
  - "README.md:47"
created: 2026-12-01
---

## Description

`NodeMain.configureLogging` only sets levels and leaves the default JUL `SimpleFormatter`, whose level names and timestamps are locale-dependent. On a German JVM the documented `WARN`/`ERROR` levels appear as `WARNUNG`/`SCHWERWIEGEND` and the timestamp is local and non-ISO. Log rules, alerting, and cross-node correlation that match `WARNING`/`SEVERE` miss the most important records.

## Reproduction

Run the packaged jar on a `de_DE` JVM: a durable actor without a replica logs `WARNUNG: [a] durable actor ... has no replica`; `--log-level DEBUG` logs `FEIN:`. The process tests hide this by forcing `-Duser.language=en`.

## Expected

A deterministic format with ISO-8601 UTC timestamps and fixed English level names.

## Actual

Locale-dependent level names and timestamps.

## Evidence

- `src/main/java/org/openmesh/vm/cli/NodeMain.java:189` — no formatter is installed.
- `README.md:47` — documents `WARN`/`ERROR` levels.

## Acceptance Criteria

- [x] `NodeMain` installs a formatter with ISO-8601 UTC timestamps and English level names.
- [x] A test asserts the format with a non-English default locale.
- [x] README/SPEC document the log line format.

## Fix

`NodeMain` installs `PlainFormatter` on every root handler: `<ISO-8601 UTC> <LEVEL> <message>` plus the throwable's stack trace. `LogFormatTest` pins the exact line, and `NodeLifecycleIT` starts the CLI with `-Duser.language=de` and asserts `WARNING` appears (not a localized level). README and SPEC §5 state the format.

Verification: `.\mvnw.cmd test`.

## Round-4 verification (2026-12-01)

The non-English-locale test now exists: `LocaleLogFormatIT` starts the CLI with `-Duser.language=de -Duser.country=DE` and asserts an ISO-8601 UTC `WARNING [a]` line. NodeLoggingTest covers the embedding path.
