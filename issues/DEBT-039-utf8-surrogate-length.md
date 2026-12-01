---
id: DEBT-039
title: "Match UTF-8 length for lone surrogates"
category: debt
severity: low
status: fixed
labels: [utf8, accounting, tests]
created: 2026-12-01
---

## Description

`Utf8.encodedLength` counted an unpaired surrogate as 3 bytes while `String.getBytes(UTF_8)` emits one replacement byte; the value feeds sender and snapshot byte budgets, so a malformed id could be rejected conservatively or accounted differently on each side.

## Fix

The counter now encodes a valid surrogate pair as 4 and an unpaired surrogate as 1, matching the encoder.

Test: `Utf8Test.loneSurrogatesMatchTheEncoder`.

Verification: `.\mvnw.cmd test`.
