---
id: SEC-028
title: "Demo binds all interfaces without authentication and the README does not warn"
loop: open-source-readiness
category: security
severity: medium
status: fixed
tier: 3
labels: [openmeshvm]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:165", "docs/specs/SPEC-openmesh-vm.md:147", "README.md:33-45"]
owner_action: false
created: 2026-12-01
---

## Description

The demo starts each node with `server.bind(new InetSocketAddress(requestedPort))`,
which listens on all interfaces. The spec states that members are trusted in v0 and
that any member can forge any control frame, but the README's two-node demo gives
no exposure warning. There is no bind-address option.

## Why It Matters for Open Source

A reader following the quick start on a shared or cloud network exposes an
unauthenticated port that accepts any host presenting a configured member id. The
spec documents this; the quick start that people actually follow does not.

## Detection / Reproduction

1. `Select-String -Path src/main/java/org/openmesh/vm/transport/TcpTransport.java -Pattern 'new InetSocketAddress\\(requestedPort\\)'` matches line 165.
2. `Select-String -Path README.md -Pattern 'bind|0.0.0.0|interface|untrusted'` returns nothing.
3. `Select-String -Path docs/specs/SPEC-openmesh-vm.md -Pattern 'trusted in v0'` matches line 147.

## Expected

The demo section states that the node listens on all interfaces, that any reachable
host can join as a member and forge control frames, and that it must not run on an
untrusted network.

## Actual

Only the spec mentions trust; the README does not.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:165` - wildcard bind.
- `docs/specs/SPEC-openmesh-vm.md:147` - "Members are trusted in v0: there is no authentication, so a member can forge any control frame".
- `README.md:33-45` - two-node demo with no caveat; `README.md:154` says only that the CLI is a demo harness.

## Acceptance Criteria

- [x] The demo section warns about the wildcard bind and the unauthenticated member model.
- [x] The warning states the demo must not run on an untrusted network.
- [x] Optionally, a `--bind <addr>` option defaults to loopback for the demo.
- [x] The build and test suite pass.

## Fix

The two-node demo section now opens with an exposure warning: the nodes bind every interface, v0 has
no authentication, any reachable host presenting a member id can forge control frames, and the demo
must not run on an untrusted network. A `--bind` option was left out of scope (the acceptance marks
it optional) and is not promised anywhere.
