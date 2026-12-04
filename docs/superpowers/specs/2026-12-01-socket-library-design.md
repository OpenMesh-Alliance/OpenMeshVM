# Design: Socket server library for OpenMeshVM

Status: approved (2026-12-01)
Related: [`docs/specs/SPEC-openmesh-vm.md`](../../specs/SPEC-openmesh-vm.md),
[`docs/intent/openmesh-vm.md`](../../intent/openmesh-vm.md),
[`tasks/plan.md`](../../../tasks/plan.md), `CHARTER.md` §4

## 1. Intent

`TcpTransport` grew out of a demo and became the whole network layer: accept loop, handshake,
simultaneous-connect arbitration, per-peer reader/writer threads, three bounded queues with byte
budgets, write watchdog, framing, and diagnostics, all in one 900-line class. Twelve findings in
`issues/` sit in that class (`BUG-048`, `BUG-057`, `BUG-059`, `BUG-060`, `BUG-061`, …), and the
lessons were relearned one at a time instead of being structure.

The owner wants a **proper socket server library**, modelled on
[thousand_island](https://hexdocs.pm/thousand_island/) (Elixir): a reusable acceptor-pool layer
that owns listener lifecycle, connection accounting, limits, timeouts, drain, and observability,
with the protocol living above it. It becomes the first piece of OpenMeshVM's foundation that a
future project can reuse without copying code.

Two decisions were taken in conversation and shape everything below:

- **Scope: server side only** (thousand_island's boundary). Outbound connections, framing, and
  the `HELLO` handshake stay with the application.
- **Order: build the layer first, adopt it second.** `TcpTransport` is switched over only after
  the library has its own green test suite, so the adoption is a deletion, not a rewrite.

The library stays **formally part of OpenMeshVM** (owner: "das ist ja auch die VM, da kommen
diese Sachen mit rein"). Later projects — databases, web servers — get their own Maven
projects; this one does not. Accordingly it ships as a package with a self-contained public API
and an extraction checkpoint, not as a separate module now (§5.1).

**Success for v1:** `TcpTransport` loses its accept loop, inbound accounting, and listener
lifecycle to the library; the library's own suite is green on JDK 21 and 25; no VM class is
imported from the library package; and a second party can start a working echo server in the
README example without reading VM code.

## 2. Goals

1. A listener can be started, suspended, resumed, and stopped with a drain deadline.
2. Connections are accepted concurrently and handed to an application handler with a defined
   lifecycle and a bounded, observable limit.
3. Timeouts are enforced at the library boundary and surfaced as events, never as silent closes.
4. Shutdown is explicit: stop accepting, let active connections finish until a deadline, then
   close the remainder and report how many were cut.
5. Handler failures are reported, not swallowed and not logged inline.
6. The library has no dependency on any other OpenMeshVM package (`runtime`, `store`,
   `transport`) and no runtime dependency at all.
7. The public API is small enough to read in one sitting and stable enough that the OpenMeshVM
   package appears to depend on a library, not on internals.
8. Adoption shrinks `TcpTransport`: no accept loop, no inbound counter, no listener management.

## 3. Non-goals for v1

- **Client/outbound connections.** Every socket in this library is accepted, never dialled.
- **Framing, codecs, message types.** Handlers see streams; length-prefixed frames stay in
  `transport/`.
- **Protocol handshakes** (`HELLO`) and authentication.
- **TLS/SSL.** The optional `Transport` seam exists so it is additive later; v1 ships TCP only.
- **HTTP, WebSocket, or any protocol server.**
- **NIO/selector event loop.** Blocking sockets and threads are the model.
- **Metrics backends, exporters, dashboards.** Events are emitted; nothing is stored.
- **Multiple listeners per `SocketServer`.** One server, one listener; run two servers instead.
- **Dynamic reconfiguration** of acceptors or limits on a running server.

## 4. Anti-goals

These would make the library a failure even if it works:

- **Adoption grows code.** If switching `TcpTransport` over adds lines, adapters, or a second
  threading model, the boundary is wrong.
- **It becomes a framework.** If the application must subclass, register callbacks in a
  lifecycle order the library chose, or fight the library for control of the socket, it has
  failed; thousand_island's handler is a handful of callbacks and nothing else.
- **It hides what it drops.** Connection-limit rejections, timeouts, and drain cut-offs must be
  visible as events. `BUG-061` was exactly this failure in the old code.
- **It duplicates Netty.** A hand-written selector/pipeline/ByteBuf layer is out of scope; the
  library is a lifecycle layer, not an I/O engine.
- **Leaks VM types upward.** If `runtime` types appear in the library's signatures, extraction
  later is a rewrite.

## 5. Constraints

- Java 21 language level, `--release 21`, Maven from `OpenMeshVM/`, JUnit 5 test-scoped only.
- **No runtime dependency of any kind**, first-party included.
- **No inline logging.** Events only (§8). This is deliberate: a telemetry package is planned
  (`tasks/plan.md`, deferred list) and the library must not pre-empt it.
- **Threading model must not repeat `BUG-048`**: two virtual threads parking on one socket lost
  wakeups on JDK 25. v1 uses platform threads for connection work by default, with a documented
  option to switch when a JDK floor allows it.
- **One listener per server**; the VM needs exactly one.
- Tests use real TCP on ephemeral ports. Integration tests may sleep; unit tests may not
  (`TestSupport.await` rule).

## 6. Approaches considered

### 6.1 Server-only acceptor layer (chosen)

thousand_island's boundary: listener lifecycle, acceptor pool, connection limits, timeouts,
drain, observability. The handler owns the socket streams; framing and the client side stay with
the application.

- **Pro:** smallest surface that is still a real library; proven boundary; the VM's protocol
  code is untouched; the accept-side complexity that caused `BUG-061` becomes structured.
- **Contra:** the write/session bugs the VM actually suffered (`BUG-048`, `BUG-057`, `BUG-059`,
  `BUG-060`) are *not* solved by this layer; `TcpTransport` keeps its queues, writer threads,
  and watchdog.

**Taken, with the contra acknowledged:** the owner chose scope A deliberately. The outbound
side is scheduled separately (§9, item 4).

### 6.2 Symmetric connection layer (rejected)

Same layer, but also owning outbound connections, a pluggable framing seam, one writer per
connection with priority classes, and a built-in write-progress watchdog.

- **Pro:** would structurally prevent all four write-side bug classes; one library serves both
  directions.
- **Contra:** a much larger API to keep stable before a second consumer exists; the egress
  policy (liveness/control/data) is VM-specific and would have to be generalised on speculation.

Rejected for v1. If the outbound work (§9) is picked up, it becomes a design of its own, not a
silent expansion of this one.

### 6.3 Separate artifact/repository first (rejected)

Ship `org.openmesh:openmesh-socket` as its own project directory and repository, consumed by
`openmesh-vm` through `mvn install`.

- **Pro:** enforced artifact boundary from day one.
- **Contra:** `CHARTER.md` §4 admits a project only if it *builds on* OpenMeshVM; a socket layer
  is the other direction, so it would need a charter amendment. It also splits a single-module
  build (`./mvnw -B test` in CI, `-cp target/classes` in process tests) into a reactor or an
  install bootstrap before there is a second consumer.

Rejected: the owner keeps it inside OpenMeshVM; later projects get their own Maven projects when
they exist.

### 6.4 Netty (rejected)

- **Pro:** mature event loop, backpressure, codecs, TLS, off-heap buffers; solves the write side.
- **Contra:** violates `SPEC` §4 ("runtime dependencies: none") and §9 ("ask first: adding any
  runtime dependency"); replaces the threading model wholesale; 2 MB+ of surface (and its own
  allocator) in a project whose point is a JDK-only runtime.

Rejected.

## 7. Design

### 7.1 Placement and dependency rule

New package `org.openmesh.vm.socket`, inside the existing `openmesh-vm` Maven module.

```
org.openmesh.vm.socket          (new, no VM imports)
├── SocketServer                start/suspend/resume/stop, info
├── SocketServerConfig          builder: port, host, acceptors, limits, timeouts, threads
├── ConnectionHandler           onConnection / onClose
├── Connection                  socket, streams, peer address, close, state
├── Transport                   listen/accept/close/sockname/peername (TCP now, SSL later)
├── ServerEvents                accepted/rejected/timeout/closed/drained/...
├── ListenerInfo, ServerStatus  small value types
└── SocketServerException
```

Dependency rule, enforced by a source-scan test: `org.openmesh.vm.socket` imports nothing from
`org.openmesh.vm.runtime`, `.store`, `.transport`, `.memory`, `.cli`, `.api`.

**Why a package and not a module:** the build stays single-module, so `.\mvnw.cmd test`,
`-cp target/classes`, the jar layout, and CI are untouched. Extraction later is mechanical
because the package already has no inward dependencies and no VM types in its signatures.

### 7.2 Public API

The types listed in §7.1 are public; everything else is package-private.

```java
SocketServer server = SocketServer.start(SocketServerConfig.builder()
        .port(7001)
        .acceptors(1)                    // default 1; bounded 1..64
        .maxConnections(1_024)           // server-wide, see 7.5
        .readTimeoutMillis(30_000)       // 0 = none
        .connectionThreads(ThreadMode.PLATFORM)
        .events(events)
        .build(),
    new ConnectionHandler() {
        public void onConnection(Connection c) throws IOException { ... }
    });

server.suspend();      // stop accepting, keep serving
server.resume();       // rebind (same port when fixed)
server.stop(Duration.ofSeconds(15));   // drain, then cut the rest
ListenerInfo info = server.listenerInfo();
```

`Connection` exposes `InputStream in()`, `OutputStream out()`, `Socket socket()`,
`InetSocketAddress remote()`, `close()`, `isOpen()`. Nothing else. No framing, no buffers, no
codec.

`ConnectionHandler` is two callbacks, not five:

```java
void onConnection(Connection c) throws IOException;   // runs on this connection's thread
default void onClose(Connection c, CloseReason reason) {}
```

A handler returns when it is done; the library closes the socket and emits `closed`.

**A `Connection` is retainable and thread-safe, and `close()` is legal from any thread.** The
application may store it (the VM stores it beside its `Session`) and close it later from another
thread: that is how the VM closes the losing socket of a simultaneous connect
(`TcpTransport.register`) and how `dropConnection` and the write watchdog abort a peer. What the
handler blocked in `read()` sees is the ordinary consequence of a closed socket: an
`IOException` (`SocketException: Socket closed`), unwinds through `onConnection`, and the library
emits exactly one `closed` event. A second `close()` is a no-op; close is idempotent.

**Close reasons come from what escapes `onConnection`.** The library does not read the socket, so
it cannot observe EOF itself; the reason is derived from the escaping exception and the library's
own intent:

| What happened | Reason |
|---|---|
| handler returned normally | `HANDLER_RETURNED` |
| handler threw `EOFException` | `PEER_CLOSED` |
| handler threw `SocketTimeoutException` | `TIMEOUT` |
| handler threw another `IOException` | `IO_ERROR` |
| handler threw a `RuntimeException` | `HANDLER_FAILED` |
| app or watchdog called `close()` | `CLOSED_BY_APP` |
| cut at the drain deadline | `DRAIN_TIMEOUT` |

A handler that swallows `EOFException` and returns normally is reported as `HANDLER_RETURNED`;
that is documented, not guessed. Adoption therefore changes one thing in the VM's reader: it lets
`EOFException` and `SocketTimeoutException` escape instead of catching them as a normal
disconnect (`TcpTransport.java:489-490`), which is a two-line change and makes the reason
truthful.

### 7.3 Accept model

- `acceptors` threads call `Transport.accept()` in a loop; each accepted socket is handed to a
  connection thread and the acceptor returns to waiting immediately.
- Default `acceptors = 1`. thousand_island defaults to 100 for BEAM process economics; on the JVM
  the useful default is 1 and the option exists for multi-listener future work.
- `SO_REUSEADDR` is set before bind; `TCP_NODELAY` is set after accept (the VM's transport
  depends on it).
- On accept failure the loop retries with a short backoff and emits `acceptFailed`; a closed
  listener ends the loop quietly.
- An accept beyond the limit is handled per §7.5, never by silently dropping the socket
  (`BUG-061`). **The acceptor never waits:** admission runs on its own short-lived thread, so a
  throttled socket cannot stall accepts for legitimate peers.

### 7.4 Threading

| Work | Thread |
|---|---|
| accept loop | platform daemon, one per acceptor |
| over-limit admission | short-lived platform daemon, one per throttled socket (§7.5) |
| connection lifetime | platform daemon per connection (`ThreadMode.PLATFORM`, default) |
| connection lifetime, virtual | opt-in via `ThreadMode.VIRTUAL` |

`ThreadMode.VIRTUAL` is offered because a server-only library hands the *whole* connection to
one thread, which is not the `BUG-048` shape (that bug needed a separate virtual reader *and*
writer parking on one socket). It is still off by default: the JDK floor in CI is 21 and the
failure mode is a silent stall, so the option must be chosen, not inherited.

Connection threads are daemons so a leaked connection cannot keep the JVM alive; `stop()` closes
them regardless.

### 7.5 Limits and throttling

`maxConnections` is **server-wide**, not per acceptor. Every acceptor shares one listener, so a
per-acceptor counter would reject a connection while another acceptor still has a free handler
slot; the enforceable cap is `maxConnections` regardless of `acceptors`. (An earlier draft copied
thousand_island's per-acceptor wording, which assumes one reuse-port listener per acceptor.) When
the server is at the cap, the accepted socket moves to an
**admission thread** which waits `maxConnectionsRetryWait` (default 1 s) up to
`maxConnectionsRetryCount` (default 5) times for a slot to free, then closes the socket and emits
`rejectedOverLimit`. A second, lower cap (`maxConnectionsPerSource`, default 64) limits how many of
those slots one remote address can hold, so a single host cannot deny service to every configured
peer by opening idle sockets. The acceptor has already returned to `accept()` before that wait
begins, so a throttled socket costs one short-lived thread, not the whole listener.

This is deliberately not "reject immediately": a short-lived burst should not surface as an error
to the peer, and a sustained overload should. Both outcomes are observable, so the caller can
tell which happened.

**OpenMeshVM configures retries to 0.** Its `maxInboundConnections` is documented as a hard cap and
`TcpTransportTest.capsInboundConnections` asserts that the second socket sees EOF within 2 s; with
the retry default it would arrive after ~5 s. Setting `maxConnectionsRetryCount(0)` keeps the hard
cap, keeps the test, and keeps `S9` true. The library default stays at 5 for generic embedders.

### 7.6 Timeouts

| Timeout | Where | Behaviour on expiry |
|---|---|---|
| `readTimeoutMillis` | `SO_TIMEOUT` on the socket, set before handoff | handler sees `SocketTimeoutException` and returns; library emits `closed(TIMEOUT)` |
| `handshakeTimeoutMillis` | library-level, only for transports that implement `handshake(Socket)` | socket closed, `closed(HANDSHAKE_TIMEOUT)` |
| `shutdownTimeout` | `stop(Duration)` | remaining sockets closed, `drained(cut)` with the count |
| `acceptBackoffMillis` | accept loop | none; retry |

TCP implements no `handshake`, so the handshake timeout is inert in v1 and exists for TLS. The
application's `HELLO` exchange is not the library's business; it happens inside
`onConnection` under the read timeout.

### 7.7 Lifecycle and shutdown

States: `NEW → RUNNING ↔ SUSPENDED → STOPPING → STOPPED`.

- `start` binds before returning; a bind failure throws, leaving the server `NEW`.
- `suspend` closes the listening socket and stops accepting. Existing connections are untouched.
- `resume` rebinds. With a fixed port this is the same port; with `port(0)` it may differ, and
  `listenerInfo()` reports the new one.
- `stop(grace)` closes the listener, emits `draining(activeConnections)`, then waits for active
  connections until the deadline. Connections still open at the deadline are closed (their
  handlers unblock with `IOException` and report `DRAIN_TIMEOUT`), and the server then **joins the
  handler threads**; the join phase is bounded by one deadline derived from the grace. Idempotent.
  Returns the drain result (finished vs. cut, and any thread that refused to exit).
- **`stop` is quiescent when the grace suffices:** it returns only after every handler thread
  exited. A handler that ignores the cut past the grace cannot be stopped safely from outside, so
  `stop` reports it instead of hiding it: `finished=false`, `stuckThreads>0`, and the status stays
  `STOPPING`. This matters because `OpenMeshNode.shutdown` frees the off-heap allocator after
  `transport.close()` (`OpenMeshNode.java:594`), so a caller that sees a stuck thread must not
  release memory the survivor can still touch.
- Because the library cannot make a blocked `read()` finish (it does not read the socket), drain
  is *push*, not *pull*: the `draining` event lets the application close its connections (the VM's
  shutdown path already closes every session), and only what the application leaves open waits
  for the deadline. A silent server whose handlers sit in `read()` would otherwise always burn the
  full grace period and report a cut.
- `suspend` is not a drain: it never touches active connections and never waits.
- If a connection handler throws, that connection closes and the server keeps running. The event
  carries the exception; nothing is logged.

### 7.8 Connection accounting

The library keeps the live set so `stop` can drain and `info()` can report
`activeConnections`. Accounting is updated under a lock that `stop` also takes, so a connection
cannot register after the drain snapshot and escape the deadline. A connection that is accepted
but whose thread has not started yet counts as active from the moment of accept.

### 7.9 Transport seam

```java
interface Transport {
    ServerSocket listen(SocketServerConfig config) throws IOException;
    Socket accept(ServerSocket listener) throws IOException;
    default void handshake(Socket socket) throws IOException {}
    void close(ServerSocket listener);
    ListenerInfo sockname(ServerSocket listener);
    InetSocketAddress peername(Socket socket);
}
```

`TcpTransport` (library, package-private) is the only implementation in v1. TLS becomes a second
implementation without touching accept, limits, drain, or events.

## 8. Events

`ServerEvents` is the only observability seam and has a no-op default. Consumers: OpenMeshVM
bridges it to `System.Logger` until `org.openmesh.vm.telemetry` exists; the telemetry package
later becomes the real consumer.

| Event | Fields |
|---|---|
| `listenerBound` | address, port |
| `accepted` | remote, activeConnections |
| `acceptFailed` | cause |
| `rejectedOverLimit` | remote, waitedMillis |
| `closed` | remote, reason (`HANDLER_RETURNED`, `PEER_CLOSED`, `TIMEOUT`, `IO_ERROR`, `HANDLER_FAILED`, `CLOSED_BY_APP`, `DRAIN_TIMEOUT`), cause |
| `draining` | activeConnections |
| `suspend`, `resume` | — |
| `drained` | finished, cut, stuckThreads |

No level, no formatting, no logger name. Mapping to levels is the consumer's job.

**Delivery contract:** events are delivered **inline on the thread that owns the fact** (the
acceptor for `acceptFailed`/`rejectedOverLimit`, the connection thread for `closed`/`draining`,
the caller for `suspend`/`resume`/`drained`) and must return promptly. This mirrors what
`TcpTransport` does today — its accept loop logs inline — so the VM's bridge to `System.Logger`
adds no new stall. The contract explicitly forbids re-entering `start/stop/suspend/resume` from
an event handler; closing a `Connection` from one is allowed. Event handlers must not block: a
slow consumer is the consumer's bug, and the library will not grow a dispatch queue for it.

## 9. Adoption in OpenMeshVM (second step, after the library is green)

1. Add `org.openmesh.vm.socket`-based accept to `TcpTransport` behind the existing tests; delete
   `acceptLoop`, `serveAccepted`, `openInbound`, `maxInboundConnections` accounting.
2. The `HELLO` handshake moves into a `ConnectionHandler` implementation that keeps the current
   validation, log-safety rules (`displayId`, `validNodeId`), and the 5 s handshake bound by
   setting the read timeout for that phase.
3. Session arbitration, per-peer queues, the writer thread, and the write watchdog stay in
   `TcpTransport`. This is the accepted cost of scope A.
4. Outbound connections: explicitly deferred. If the write-side findings are to be solved
   structurally, that is a separate design decision, not a v1 of this library.
5. Spec sync: `SPEC-openmesh-vm.md` §3.2 (threading: accept moves to the library), new §3.3, §4
   (still zero runtime dependencies, first-party included), §6 (new package in the structure).

## 10. Testing strategy

Unit tests for config validation, state transitions, and accounting; integration tests on
ephemeral ports with `TestSupport.await`-style deadlines for everything that involves a socket.
No unit test sleeps.

Acceptance matrix:

| ID | Criterion | Proof |
|---|---|---|
| S1 | 100 concurrent clients get served and every connection is accounted once | `ConcurrentAcceptanceTest` |
| S2 | `stop(grace)` finishes active work and cuts the rest at the deadline, reporting both counts | `DrainTest` |
| S3 | Over-limit accepts are throttled on an admission thread, then rejected, and the rejection is an event; the acceptor keeps accepting meanwhile | `ConnectionLimitTest` |
| S4 | `suspend` stops accepting while existing connections keep working; `resume` rebinds | `SuspendResumeTest` |
| S5 | Read timeout closes with `TIMEOUT`, not a silent EOF | `ReadTimeoutTest` |
| S6 | A throwing handler closes only its connection and emits `closed(HANDLER_FAILED, cause)` | `HandlerFailureTest` |
| S7 | The package imports nothing from other VM packages | `PackageBoundaryTest` (source scan) |
| S8 | `pom.xml` has no runtime dependency after the change | `mvn dependency:tree` in CI, asserted |
| S9 | `TcpTransport` is smaller in lines and its existing suite passes unchanged | `TcpTransportTest`, `ProcessFailoverIT` |
| S10 | Server works on JDK 21 and 25 (both CI legs) | CI matrix |
| S11 | A retained `Connection` closed from a foreign thread unblocks its handler once and emits `closed(CLOSED_BY_APP)`; a second close is a no-op | `ExternalCloseTest` |
| S12 | `stop` joins every handler thread against one grace-derived deadline and reports a handler that ignored the cut via `finished=false`/`stuckThreads` | `QuiescentStopTest` |

## 11. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| A second threading model appears in `TcpTransport` (library thread + app writer) | Confusion, double-close bugs | Close is idempotent and callable from any thread; the library is the only writer of the socket *state*, the app only writes bytes |
| Drain collapses to "wait the full deadline" because handlers sit in `read()` | Slow shutdown, misleading `drained(cut)` | `draining` event gives the app the exit; the VM's shutdown already closes its sessions; `stop` still guarantees quiescence |
| Drain deadline too short for VM snapshots | Cut connections in normal shutdown | VM uses a generous deadline; `drained(cut)` is observable and logged by the VM |
| Package-private API leaks through public types | Extraction later breaks | Only the five public types may appear in signatures; `PackageBoundaryTest` |
| Hidden dependence on `Session` semantics in the handler | Adoption needs a rewrite | Adoption step 1 is behind the existing transport tests, not a new test suite |
| Over-generalising for a consumer that does not exist | Dead options (`acceptors`, `VIRTUAL`) | Keep defaults at the VM's needs; each option has a named future user |

## 12. Decisions taken in this design (owner can veto any of these)

| Decision | Call | Why |
|---|---|---|
| Scope | Server-side only | Owner's choice (approach A); keeps the layer small and honest |
| Order | Library first, adoption second | Owner's choice; adoption is then a deletion |
| Placement | Package `org.openmesh.vm.socket` in the existing module, not a new Maven module | No build restructure; extraction stays mechanical |
| Ownership | Part of OpenMeshVM, not a separate alliance project | Owner's choice; avoids a `CHARTER.md` §4 amendment |
| Dependency direction | Library imports no VM package | Makes the artifact boundary real today |
| Logging | None; events only | Telemetry package is planned; prevents a logging dependency baked in early |
| Default threading | Platform threads per connection; virtual opt-in | `BUG-048`: the failure is silent, so it must be chosen |
| Default acceptors | 1 | The VM has one listener; 100 is BEAM-specific |
| TLS | Out of v1, seam prepared | No cert infrastructure, no consumer |
| Outbound sockets | Out of v1 | Scope A; separate decision if pursued |
| `Connection` lifetime | Retainable, thread-safe, `close()` from any thread, idempotent | The VM closes sessions from the registry, the watchdog, and session arbitration (`TcpTransport.register`, `dropConnection`) |
| Close reason source | Derived from what escapes `onConnection`, plus library intent for app-close and drain | The library never reads the socket; `EOF` is only visible to the handler |
| `stop` contract | Quiescent when the grace suffices; a stuck handler is reported (`finished=false`, status `STOPPING`), never hidden | `OpenMeshNode.shutdown` frees off-heap memory right after `transport.close()` |
| Over-limit wait | On an admission thread, never on the acceptor; VM sets retries to 0 | Keeps the acceptor live and keeps `capsInboundConnections` unchanged |
| Event delivery | Inline on the owning thread; must not block; no re-entry into lifecycle | Same cost as today's inline logging; no dispatch machinery |

## 13. Left to the builder

- Exact config defaults and validation messages.
- Whether `Connection` is a class or an interface (must not leak `Session`).
- Error taxonomy for `CloseReason` beyond the listed values.
- Internal structure of the accept loop and the live-connection registry.
- Test helper shape for the ephemeral-port suite.
- README example for a second-party consumer (required for S-criterion "readable in one sitting").
