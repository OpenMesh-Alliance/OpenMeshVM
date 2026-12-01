---
id: BUG-063
title: "Expose the deterministic log format to embedders"
category: bug
severity: medium
status: fixed
labels: [observability, logging, embedding]
files:
  - "src/main/java/org/openmesh/vm/runtime/NodeLogging.java:1"
  - "README.md:81"
  - "docs/specs/SPEC-openmesh-vm.md:162"
created: 2026-12-01
---

## Description

The ISO-8601/English-level formatter was private to the CLI. A node started through the documented embedding API logged through JUL's default formatter, which localizes level names and timestamps (`Dez. 01, 2026 ... WARNUNG`) on non-English JVMs.

## Fix

Public `NodeLogging.install(Level|String)` installs the deterministic formatter on the JUL root logger; `NodeMain` delegates to it. README and SPEC document the call.

Tests: `LogFormatTest`, `NodeLoggingTest.anEmbedderGetsIsoUtcEnglishLevelsOnAGermanJvm`, `LocaleLogFormatIT.aGermanJvmStillLogsIsoUtcWithEnglishLevels`.

Verification: `.\mvnw.cmd test`.
