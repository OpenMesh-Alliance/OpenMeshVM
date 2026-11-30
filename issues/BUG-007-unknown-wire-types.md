---
id: BUG-007
title: "Align unknown-wire-type handling with the spec"
category: bug
severity: medium
status: fixed
labels: [protocol, compatibility, documentation]
files:
  - "docs/specs/SPEC-openmesh-vm.md:134"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:239"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:284"
  - "src/test/java/org/openmesh/vm/transport/CodecTest.java:46"
created: 2026-11-30
---

## Description

The spec promises that unknown message types are logged and ignored for forward compatibility. The codec instead throws `ProtocolException`, the transport treats that as a connection failure and closes the session, and `CodecTest` locks in rejection. A mixed-version peer sending one newer frame loses the whole link.

## Reproduction

1. Connect to a node with a valid `HELLO`.
2. Send one frame whose payload starts with type byte `99`.
3. Observe the session close (and, before BUG-003 is fixed, the peer marked dead).

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-repro\src\org\openmesh\vm\runtime\ReproUnknownType.java`.

## Expected

Either the documented behavior holds (unknown type logged, frame skipped, session stays open, later frames handled) or the spec/README is amended first to state that unknown types are fatal in v0 and there is no wire compatibility guarantee.

## Actual

Observed:

```
alive(a) before malformed frame: true
INFORMATION: node a is dead
alive(a) after unknown frame: false
REPRODUCED: unknown message type killed the connection and the peer
```

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:134` — "Unknown message types are logged and ignored".
- `src/main/java/org/openmesh/vm/transport/Codec.java:239` — throws on unknown type.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:284` — closes the session on `ProtocolException`.
- `src/test/java/org/openmesh/vm/transport/CodecTest.java:46` — asserts the opposite of the spec.
- `docs/specs/SPEC-openmesh-vm.md:15` — requires a versioned wire format; no version negotiation exists.

## Acceptance Criteria

- [ ] Spec, Javadoc, and tests state the same rule.
- [ ] If "ignore" is chosen, a raw-frame test proves the session stays open and a later valid frame is handled.
- [ ] Full suite passes.

## Fix

The codec now represents an unrecognised type byte as `WireMessage.Unknown(type)` instead of throwing; the transport logs it at `DEBUG` and skips that frame without closing the session. Encoding an `Unknown` is rejected, and the previous trailing-byte check still applies to known messages.

Test: `UnknownWireTypeTest.anUnknownFrameIsIgnoredAndTheSessionStaysOpen` sends type 99 followed by a valid `TELL` and asserts the actor processes it. Verification: `.\mvnw.cmd test` (46 tests, 0 failures).
