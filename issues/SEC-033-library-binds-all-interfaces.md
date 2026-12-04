---
id: SEC-033
title: "Socket library defaults to binding every interface"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServerConfig.java:92", "README.md:130"]
owner_action: false
created: 2026-12-01
---

## Description

`host` defaults to `0.0.0.0`, and the README example (`builder().port(9100)`) inherits it. `host` is
validated only as non-blank, so a typo widens exposure instead of failing.

## Why It Matters

A stand-alone library hands embedders an unauthenticated listener on every interface by copying the
example. This is distinct from SEC-028, which covers only the demo node.

## Detection / Reproduction

Start the README echo server; `netstat -ano | findstr :9100` shows `0.0.0.0:9100`.

## Expected

Loopback by default, wildcard only on an explicit call.

## Actual

Wildcard by default, silently.

## Acceptance Criteria

- [x] The default is loopback, or the wildcard requires an explicit call.
- [x] The README shows the explicit choice.
- [x] Full suite green.

## Fix

`SocketServerConfig` defaults `host` to `127.0.0.1`; binding every interface requires an explicit
`host("0.0.0.0")`. `TcpTransport` keeps the VM's cluster behavior by choosing the wildcard
explicitly, and the README example shows the loopback host plus how to expose the server.

Test: `SocketServerConfigTest.defaultsToLoopback`.

Verification: `.\mvnw.cmd -B test` -> 369 tests, 0 failures.