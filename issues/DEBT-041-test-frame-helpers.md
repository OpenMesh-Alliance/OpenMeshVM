---
id: DEBT-041
title: "Share the guarded frame I/O helper across protocol tests"
category: debt
severity: low
status: fixed
labels: [tests, duplication, hardening]
created: 2026-12-01
---

## Description

Fourteen test files re-implemented `readFrame`/`writeFrame`; the copies had drifted from `TestPeer`, did not reject a corrupt length before allocating, and differed in writer synchronization.

## Fix

`TestFrames.readFrame`/`writeFrame` is the single implementation, enforcing `Codec.MAX_BYTES` and synchronizing writers. The local helpers delegate to it.

Verification: `.\mvnw.cmd test`.
