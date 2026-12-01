---
id: SEC-017
title: "Make the cluster listener bind address configurable and default to loopback"
category: bug
severity: medium
status: fixed
labels: [security, transport, configuration]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:108"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:151"
created: 2026-12-01
---

## Description

The node binds `new InetSocketAddress(requestedPort)`, which resolves to the wildcard address.
The CLI and builder expose only a port, so the unauthenticated, plaintext cluster protocol is
reachable from every attached network even though the demo and tests use loopback.

## Reproduction

1. Start `NodeMain --id a --port 0`.
2. Inspect the listening socket: `Get-NetTCPConnection -State Listen -LocalPort <port>` shows
   `LocalAddress = ::` (or `0.0.0.0`).
3. Connect from a non-loopback interface; the node accepts the connection.

## Expected

The bind address is operator-configurable and defaults to loopback, or the wildcard requirement
and the required network isolation are documented as a deployment prerequisite.

## Actual

The listener always binds the wildcard address.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:108` — wildcard bind.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:151` — no host/bind option.
- `OpenMeshNode.Builder` exposes only a port.

## Acceptance Criteria

- [ ] A started node binds only the configured interface, defaulting to loopback.
- [ ] A test asserts the bound address; the CLI and builder expose the setting.
- [ ] The project's build and test suite pass.

## Fix

The listener now defaults to `127.0.0.1` and is configurable via
`TcpTransport.bindAddress`, `OpenMeshNode.Builder.bindAddress`, and CLI `--bind`. Added
`TcpTransportTest.bindsLoopbackByDefaultAndAcceptsAConfiguredAddress`.

Verification: `.\mvnw.cmd test` → 122 tests, 0 failures.
