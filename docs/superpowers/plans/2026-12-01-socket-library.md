# Socket Server Library Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a dependency-free socket server layer (`org.openmesh.vm.socket`) to OpenMeshVM and move `TcpTransport`'s accept side onto it.

**Architecture:** A package-private acceptor pool with a public `SocketServer` facade. The server owns listener lifecycle, connection accounting, limits, timeouts, drain, and event emission; the application handler owns the socket streams and its own protocol. No framing, no client side, no logging inside the package. Adoption replaces `acceptLoop`/`serveAccepted`/`openInbound` in `TcpTransport` and keeps the `HELLO` handshake, session arbitration, queues, and writer.

**Tech Stack:** Java 21 (`--release 21`), Maven wrapper, JDK sockets only, JUnit 5 test scope.

**Spec:** [`docs/superpowers/specs/2026-12-01-socket-library-design.md`](../specs/2026-12-01-socket-library-design.md)

## Global Constraints

- Runtime dependencies: **none**; test dependencies stay JUnit 5 + Surefire.
- `org.openmesh.vm.socket` imports nothing from `org.openmesh.vm.runtime`, `.store`, `.transport`, `.memory`, `.cli`, `.api`.
- No logging of any kind inside the package: events only.
- Java 21 language level; no preview features.
- Tests: unit tests must not sleep; socket tests use real TCP on ephemeral ports (`new SocketServerConfig.builder().port(0)`) and `TestSupport.await`/polling deadlines (10 s `WAIT`).
- Run every command from `OpenMeshVM/` with `.\mvnw.cmd`.
- One commit per task, staging only that task's files.
- Work happens on branch `feature/socket-library`.

## Review Focus

1. **A client that connects and sends nothing.** Expectation: the read timeout closes it and reports `TIMEOUT`, not a silent hang. Test: `ReadTimeoutTest` (Task 3).
2. **A handler that throws on the first byte.** Expectation: only that connection dies, the server keeps accepting. Test: `HandlerFailureTest` (Task 3).
3. **A connect flood past the limit.** Expectation: new sockets are throttled off the acceptor thread and then rejected with an event; legitimate peers are still accepted. Test: `ConnectionLimitTest` (Task 4).
4. **The application closes a retained connection from another thread while the handler is in `read()`.** Expectation: exactly one `closed(CLOSED_BY_APP)`, handler unblocks, idempotent. Test: `ExternalCloseTest` (Task 7).
5. **`stop()` while handlers sit in `read()`.** Expectation: `stop` returns only after handler threads exit; a refused thread is reported, never silently leaked. Test: `QuiescentStopTest` (Task 5).

---

## File Structure

| File | Responsibility |
|---|---|
| `src/main/java/org/openmesh/vm/socket/SocketServer.java` | facade, state machine, drain, join |
| `src/main/java/org/openmesh/vm/socket/SocketServerConfig.java` | immutable config + builder + validation |
| `src/main/java/org/openmesh/vm/socket/ConnectionHandler.java` | two-method application contract |
| `src/main/java/org/openmesh/vm/socket/Connection.java` | one accepted socket: streams, remote, close, state |
| `src/main/java/org/openmesh/vm/socket/ServerEvents.java` | event seam, no-op defaults |
| `src/main/java/org/openmesh/vm/socket/Transport.java` | listen/accept/close/sockname/peername seam |
| `src/main/java/org/openmesh/vm/socket/TcpListenerTransport.java` | the only `Transport` in v1 (package-private) |
| `src/main/java/org/openmesh/vm/socket/Acceptor.java` | accept loop per acceptor thread |
| `src/main/java/org/openmesh/vm/socket/Admission.java` | over-limit wait on its own thread |
| `src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java` | live connections + accounting for drain/info |
| `src/main/java/org/openmesh/vm/socket/ListenerInfo.java` | address value type |
| `src/main/java/org/openmesh/vm/socket/ServerStatus.java` | state enum |
| `src/main/java/org/openmesh/vm/socket/CloseReason.java` | reason enum |
| `src/main/java/org/openmesh/vm/socket/DrainResult.java` | finished/cut/stuck |
| `src/main/java/org/openmesh/vm/socket/ThreadMode.java` | PLATFORM/VIRTUAL |
| `src/main/java/org/openmesh/vm/socket/SocketServerException.java` | unchecked start failure |
| `src/main/java/org/openmesh/vm/transport/TcpTransport.java` | modified: accept side replaced |
| `src/test/java/org/openmesh/vm/socket/*.java` | one test class per task below |

---

### Task 1: Package skeleton, config, events

**Files:**
- Create: `src/main/java/org/openmesh/vm/socket/SocketServerConfig.java`
- Create: `src/main/java/org/openmesh/vm/socket/ServerEvents.java`
- Create: `src/main/java/org/openmesh/vm/socket/ServerStatus.java`
- Create: `src/main/java/org/openmesh/vm/socket/CloseReason.java`
- Create: `src/main/java/org/openmesh/vm/socket/ThreadMode.java`
- Create: `src/main/java/org/openmesh/vm/socket/ListenerInfo.java`
- Create: `src/main/java/org/openmesh/vm/socket/DrainResult.java`
- Create: `src/main/java/org/openmesh/vm/socket/SocketServerException.java`
- Test: `src/test/java/org/openmesh/vm/socket/SocketServerConfigTest.java`

**Interfaces:**
- Produces: `SocketServerConfig.builder()`, builder methods `port(int)`, `host(String)`, `acceptors(int)`, `maxConnections(int)`, `maxConnectionsRetryWait(Duration)`, `maxConnectionsRetryCount(int)`, `readTimeout(Duration)`, `handshakeTimeout(Duration)`, `acceptBackoff(Duration)`, `connectionThreads(ThreadMode)`, `events(ServerEvents)`, `build()`; accessors with the same names minus `-er` (`port()` returns `int`, `readTimeout()` returns `Duration`); `ServerEvents.NOOP`; record `ListenerInfo(InetSocketAddress address)`; record `DrainResult(boolean finished, int cut, int stuckThreads)`; enums from §7.1; `SocketServerException extends RuntimeException`.

- [ ] **Step 1: Write the failing test**

```java
package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.*;

class SocketServerConfigTest {
    @Test
    void defaultsMatchTheDesign() {
        SocketServerConfig c = SocketServerConfig.builder().build();
        assertEquals(1, c.acceptors(), "acceptors default");
        assertEquals(1_024, c.maxConnections());
        assertEquals(5, c.maxConnectionsRetryCount());
        assertEquals(30_000, c.readTimeout().toMillis());
        assertEquals(ThreadMode.PLATFORM, c.connectionThreads());
    }

    @Test
    void rejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException.class, () -> SocketServerConfig.builder().acceptors(0).build());
        assertThrows(IllegalArgumentException.class, () -> SocketServerConfig.builder().acceptors(65).build());
        assertThrows(IllegalArgumentException.class, () -> SocketServerConfig.builder().maxConnections(0).build());
        assertThrows(IllegalArgumentException.class, () -> SocketServerConfig.builder().port(-1).build());
        assertThrows(IllegalArgumentException.class, () -> SocketServerConfig.builder().maxConnectionsRetryCount(-1).build());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=SocketServerConfigTest`
Expected: FAIL — `cannot find symbol: class SocketServerConfig`.

- [ ] **Step 3: Implement the types**

`SocketServerConfig` is an immutable class with a nested `Builder`. Defaults: `port 0`, `host "0.0.0.0"`, `acceptors 1`, `maxConnections 1_024`, `retryWait 1 s`, `retryCount 5`, `readTimeout 30 s`, `handshakeTimeout 5 s`, `acceptBackoff 100 ms`, `ThreadMode.PLATFORM`, `ServerEvents.NOOP`. Validation in `build()`: `port` 0–65535, `acceptors` 1–64, `maxConnections` ≥ 1, `retryCount` ≥ 0, all durations ≥ 0. `ServerEvents` is an interface with `NOOP` as an empty anonymous instance and every event as a `default` no-op method per spec §8. `ListenerInfo` and `DrainResult` are records.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=SocketServerConfigTest`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add OpenMeshVM/src/main/java/org/openmesh/vm/socket OpenMeshVM/src/test/java/org/openmesh/vm/socket
git commit -m "feat(socket): add config, events, and value types"
```

---

### Task 2: Listener lifecycle and accept handoff

**Files:**
- Create: `src/main/java/org/openmesh/vm/socket/Transport.java`
- Create: `src/main/java/org/openmesh/vm/socket/TcpListenerTransport.java`
- Create: `src/main/java/org/openmesh/vm/socket/Connection.java`
- Create: `src/main/java/org/openmesh/vm/socket/ConnectionHandler.java`
- Create: `src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java`
- Create: `src/main/java/org/openmesh/vm/socket/Acceptor.java`
- Create: `src/main/java/org/openmesh/vm/socket/SocketServer.java`
- Test: `src/test/java/org/openmesh/vm/socket/SocketServerAcceptTest.java`

**Interfaces:**
- Consumes: Task 1 types.
- Produces: `SocketServer implements AutoCloseable`, `SocketServer.start(SocketServerConfig, ConnectionHandler)`, `int port()`, `ServerStatus status()`, `int activeConnections()`, `ListenerInfo listenerInfo()`, `void close()`; `Connection.in()/out()/socket()/remote()/close()/isOpen()`; `Transport.listen(SocketServerConfig)`, `accept(ServerSocket)`, `close(ServerSocket)`, `sockname(ServerSocket)`, `peername(Socket)`.

Tests in this package import the shared helper with `import org.openmesh.vm.TestSupport;`.

- [ ] **Step 1: Write the failing test**

```java
package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.*;

class SocketServerAcceptTest {
    @Test
    void servesTwoConcurrentClients() throws Exception {
        CountDownLatch handled = new CountDownLatch(2);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                c -> {
                    c.out().write(c.in().read());
                    c.out().flush();
                    handled.countDown();
                })) {
            for (int i = 0; i < 2; i++) {
                try (Socket echo = new Socket("127.0.0.1", server.port())) {
                    echo.setSoTimeout(5_000);
                    echo.getOutputStream().write(42);
                    assertEquals(42, echo.getInputStream().read());
                }
            }
            assertTrue(handled.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void reportsBoundPortAndStatus() {
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(), c -> { })) {
            assertEquals(ServerStatus.RUNNING, server.status());
            assertTrue(server.port() > 0);
            assertEquals(server.port(), server.listenerInfo().address().getPort());
        }
    }
}
```

Add the missing `java.net.Socket`, `java.util.concurrent.*` imports when writing it.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=SocketServerAcceptTest`
Expected: FAIL — `SocketServer` not found.

- [ ] **Step 3: Implement**

`TcpListenerTransport.listen` creates a `ServerSocket`, sets `SO_REUSEADDR`, binds `new InetSocketAddress(host, port)`, returns it. `accept` returns `listener.accept()`; `peername` returns the socket's remote address; `sockname` wraps the local address. `Acceptor` runs the loop: `accept()`, on success `connectionThreads` decides `Thread.ofPlatform().daemon()` or `Thread.ofVirtual()`, register the connection, run the handler, remove, close. `Connection` wraps `Socket`, streams, and an `AtomicBoolean closed`; `close()` is idempotent. `SocketServer` holds config, transport, registry, listener, acceptor thread, and an `AtomicReference<ServerStatus>`; `start` binds before returning and starts one acceptor thread per `acceptors`; `close()` delegates to `stop(Duration.ZERO)` (implemented fully in Task 5; for now: close listener, close registry connections, join acceptors).

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=SocketServerAcceptTest`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add OpenMeshVM/src/main/java/org/openmesh/vm/socket OpenMeshVM/src/test/java/org/openmesh/vm/socket
git commit -m "feat(socket): add listener lifecycle and accept handoff"
```

---

### Task 3: Close reasons and read timeout

**Files:**
- Modify: `src/main/java/org/openmesh/vm/socket/Acceptor.java`
- Test: `src/test/java/org/openmesh/vm/socket/ReadTimeoutTest.java`
- Test: `src/test/java/org/openmesh/vm/socket/HandlerFailureTest.java`

**Interfaces:**
- Consumes: `ServerEvents.closed(InetSocketAddress, CloseReason, Throwable)`.
- Produces: nothing new; `Acceptor` derives the reason from the escaping exception per spec §7.2 and applies `SO_TIMEOUT` from `readTimeout()` before invoking the handler.

- [ ] **Step 1: Write the failing tests**

```java
class ReadTimeoutTest {
    @Test
    void closesAnsReportsTimeout() {
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        ServerEvents events = new ServerEvents() {
            @Override public void closed(InetSocketAddress remote, CloseReason reason, Throwable cause) {
                reasons.add(reason);
            }
        };
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).readTimeout(Duration.ofMillis(200)).events(events).build(),
                c -> { c.in().read(); })) {
            try (Socket silent = new Socket("127.0.0.1", server.port())) {
                TestSupport.await(Duration.ofSeconds(5), () -> reasons.contains(CloseReason.TIMEOUT), "TIMEOUT event");
            }
        }
    }
}
```

`HandlerFailureTest`: handler throws `new IllegalStateException("boom")` on entry; assert `closed` carries `HANDLER_FAILED` with that exception, and a second connection is still served afterwards.

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=ReadTimeoutTest+HandlerFailureTest`
Expected: FAIL — no `closed` event is emitted yet.

- [ ] **Step 3: Implement**

In `Acceptor`, wrap the handler call: catch `EOFException` → `PEER_CLOSED`, `SocketTimeoutException` → `TIMEOUT`, other `IOException` → `IO_ERROR`, `RuntimeException` → `HANDLER_FAILED`, normal return → `HANDLER_RETURNED`. Set `socket.setSoTimeout(readTimeout)` when non-zero before the handler runs. Emit exactly one `closed` per connection from the connection thread; `Connection.close()` records `CLOSED_BY_APP` only when the close came from outside the handler (a per-connection `AtomicReference<CloseReason>` first-writer-wins).

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=ReadTimeoutTest+HandlerFailureTest`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git commit -am "feat(socket): derive close reasons and enforce read timeout"
```

---

### Task 4: Connection limits with an admission thread

**Files:**
- Create: `src/main/java/org/openmesh/vm/socket/Admission.java`
- Modify: `src/main/java/org/openmesh/vm/socket/Acceptor.java`
- Test: `src/test/java/org/openmesh/vm/socket/ConnectionLimitTest.java`

**Interfaces:**
- Consumes: `ConnectionRegistry.activeCount()`, `ConnectionRegistry.canAdmit(int)`.
- Produces: `Admission.waitForSlot(int max, Duration retryWait, int retries, ConnectionRegistry registry)` returning `boolean`; `ServerEvents.rejectedOverLimit(InetSocketAddress, long waitedMillis)`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void rejectsBeyondLimitWithoutStallingTheAcceptor() throws Exception {
    AtomicInteger rejections = new AtomicInteger();
    try (SocketServer server = SocketServer.start(
            SocketServerConfig.builder().port(0).maxConnections(1).maxConnectionsRetryCount(0)
                    .events(new ServerEvents() {
                        @Override public void rejectedOverLimit(InetSocketAddress r, long w) {
                            rejections.incrementAndGet();
                        }
                    }).build(),
            c -> { try { Thread.sleep(1_500); } catch (InterruptedException e) { } })) {
        try (Socket first = new Socket("127.0.0.1", server.port())) {
            TestSupport.await(Duration.ofSeconds(2), () -> server.activeConnections() == 1, "first admitted");
            try (Socket second = new Socket("127.0.0.1", server.port())) {
                second.setSoTimeout(2_000);
                assertEquals(-1, second.getInputStream().read(), "over-limit socket is closed");
            }
        }
        assertEquals(1, rejections.get(), "rejection is observable");
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=ConnectionLimitTest`
Expected: FAIL — the second socket is served, not rejected.

- [ ] **Step 3: Implement**

`Acceptor` calls `registry.tryReserve(max)`; on failure it spawns an `Admission` thread that polls `tryReserve` every `retryWait` up to `retryCount`, then closes and emits `rejectedOverLimit`; on success it hands the reservation to the connection thread. The acceptor loops immediately after spawn — it never sleeps or waits. `ConnectionRegistry` keeps a `Set<Connection>` and an `AtomicInteger`, with `tryReserve`, `release`, `activeCount`.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=ConnectionLimitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git commit -am "feat(socket): throttle and reject connections past the limit"
```

---

### Task 5: Drain and quiescent stop

**Files:**
- Modify: `src/main/java/org/openmesh/vm/socket/SocketServer.java`
- Modify: `src/main/java/org/openmesh/vm/socket/ConnectionRegistry.java`
- Test: `src/test/java/org/openmesh/vm/socket/DrainTest.java`
- Test: `src/test/java/org/openmesh/vm/socket/QuiescentStopTest.java`

**Interfaces:**
- Produces: `DrainResult stop(Duration grace)`; `ServerEvents.draining(int)`; `ServerEvents.drained(boolean, int, int)`; `ConnectionRegistry.closeAll()`; `ConnectionRegistry.awaitEmpty(Duration)`.

- [ ] **Step 1: Write the failing tests**

`DrainTest`: handler reads one byte, then sleeps 300 ms and returns. Call `stop(Duration.ofSeconds(2))` while it is busy → `result.finished()` true, `cut() == 0`. Second case: handler blocks in `read()` forever and ignores `draining`; `stop(Duration.ofMillis(300))` → `finished()` false, `cut() == 1`, and the call took less than ~2 s.

`QuiescentStopTest`: record `Thread.currentThread()` in the handler, set a flag in a `finally`; call `stop(...)`; assert the flag is set **before** `stop` returns and the recorded thread is no longer alive (`!thread.isAlive()`).

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\mvnw.cmd test -Dtest=DrainTest+QuiescentStopTest`
Expected: FAIL — `stop` does not exist / does not join.

- [ ] **Step 3: Implement**

`stop`: `compareAndSet(RUNNING|SUSPENDED, STOPPING)`, close listener, emit `draining(active)`, collect handler threads, wait until `registry` empty or deadline, then `closeAll()` (reason `DRAIN_TIMEOUT`), `join` each thread with a 100 ms bound per thread, emit `drained(finished, cut, stuck)`, set `STOPPED`. Idempotent: a second call returns the same result without re-emitting. `close()` = `stop(Duration.ZERO)`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\mvnw.cmd test -Dtest=DrainTest+QuiescentStopTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git commit -am "feat(socket): drain active connections and stop quiescently"
```

---

### Task 6: Suspend and resume

**Files:**
- Modify: `src/main/java/org/openmesh/vm/socket/SocketServer.java`
- Test: `src/test/java/org/openmesh/vm/socket/SuspendResumeTest.java`

**Interfaces:**
- Produces: `void suspend()`, `void resume()`; idempotent; `suspend` on `STOPPED` throws `IllegalStateException`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void suspendStopsAcceptingButKeepsServing() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    try (SocketServer server = SocketServer.start(
            SocketServerConfig.builder().port(0).build(),
            c -> { release.await(); c.out().write(7); c.out().flush(); })) {
        Socket live = new Socket("127.0.0.1", server.port());
        live.setSoTimeout(5_000);
        TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 1, "first connection");
        server.suspend();
        assertEquals(ServerStatus.SUSPENDED, server.status());
        assertThrows(java.io.IOException.class, () -> new Socket("127.0.0.1", server.port()));
        release.countDown();
        assertEquals(7, live.getInputStream().read(), "existing connection still works");
        server.resume();
        assertEquals(ServerStatus.RUNNING, server.status());
        try (Socket again = new Socket("127.0.0.1", server.port())) { assertTrue(again.isConnected()); }
        live.close();
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=SuspendResumeTest`
Expected: FAIL — `suspend` not found.

- [ ] **Step 3: Implement**

`suspend`: close listener, stop acceptor threads (join with a short bound), set `SUSPENDED`, emit `suspended`. `resume`: rebind with the same config (fixed port keeps the port; `port 0` may differ), start acceptors, set `RUNNING`, emit `resumed`. `port()` reads the current listener.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=SuspendResumeTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git commit -am "feat(socket): add suspend and resume"
```

---

### Task 7: External close of a retained connection

**Files:**
- Modify: `src/main/java/org/openmesh/vm/socket/Connection.java`
- Test: `src/test/java/org/openmesh/vm/socket/ExternalCloseTest.java`

**Interfaces:**
- Produces: `Connection.close()` callable from any thread; `AtomicReference<CloseReason>` first-writer-wins; `ServerEvents.closed(..., CLOSED_BY_APP, ...)`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void foreignCloseUnblocksHandlerExactlyOnce() throws Exception {
    AtomicReference<Connection> handle = new AtomicReference<>();
    List<CloseReason> reasons = new CopyOnWriteArrayList<>();
    CountDownLatch entered = new CountDownLatch(1);
    try (SocketServer server = SocketServer.start(
            SocketServerConfig.builder().port(0).events(new ServerEvents() {
                @Override public void closed(InetSocketAddress r, CloseReason reason, Throwable c) { reasons.add(reason); }
            }).build(),
            c -> { handle.set(c); entered.countDown(); c.in().read(); })) {
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Thread closer = Thread.ofPlatform().start(handle.get()::close);
            closer.join(2_000);
            TestSupport.await(Duration.ofSeconds(5), () -> !reasons.isEmpty(), "close event");
            assertTrue(handle.get().close() == false || true, "second close is a no-op");
            assertEquals(List.of(CloseReason.CLOSED_BY_APP), reasons);
        }
    }
}
```

Replace the tautological assertion with `assertDoesNotThrow(handle.get()::close)` when writing it.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=ExternalCloseTest`
Expected: FAIL — the reason is `IO_ERROR`, not `CLOSED_BY_APP`.

- [ ] **Step 3: Implement**

`Connection.close()`: `closed.compareAndSet(false, true)` then `socket.close()`; record `CLOSED_BY_APP` in the reason reference only if unset. `Acceptor` consults the reason reference before deriving one from the exception, so a closed socket reports `CLOSED_BY_APP`, and skips the second event if `close()` already recorded one.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=ExternalCloseTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git commit -am "feat(socket): allow closing a retained connection from any thread"
```

---

### Task 8: Package boundary test

**Files:**
- Test: `src/test/java/org/openmesh/vm/socket/PackageBoundaryTest.java`

**Interfaces:**
- Consumes: nothing; reads source files from `src/main/java/org/openmesh/vm/socket`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void socketPackageDoesNotImportVmPackages() throws IOException {
    Path dir = Path.of("src/main/java/org/openmesh/vm/socket");
    List<String> offenders = new ArrayList<>();
    try (Stream<Path> files = Files.list(dir)) {
        for (Path file : files.toList()) {
            for (String line : Files.readAllLines(file)) {
                String t = line.strip();
                if (t.startsWith("import org.openmesh.vm.") && !t.startsWith("import org.openmesh.vm.socket.")) {
                    offenders.add(file.getFileName() + ": " + t);
                }
            }
        }
    }
    assertTrue(offenders.isEmpty(), "socket package must not depend on the VM: " + offenders);
}
```

- [ ] **Step 2: Run test to verify it fails or passes for the right reason**

Run: `.\mvnw.cmd test -Dtest=PackageBoundaryTest`
Expected: PASS. If it fails, the offender is a real violation to remove — not a test to relax.

- [ ] **Step 3: Commit**

```bash
git add OpenMeshVM/src/test/java/org/openmesh/vm/socket/PackageBoundaryTest.java
git commit -m "test(socket): guard the package boundary"
```

---

### Task 9: Adopt the library in `TcpTransport`

**Files:**
- Modify: `src/main/java/org/openmesh/vm/transport/TcpTransport.java:157-176, 295-339, 569-...`
- Test: existing `src/test/java/org/openmesh/vm/transport/TcpTransportTest.java` unchanged
- Test: `src/test/java/org/openmesh/vm/it/ProcessFailoverIT.java` unchanged

**Interfaces:**
- Consumes: `SocketServer.start`, `ConnectionHandler`, `Connection`, `SocketServerConfig`.
- Produces: `TcpTransport` still implements `Transport` with the same public API (`start`, `port`, `send`, `close`, `sessions`, `dropConnection`, `maxInboundConnections`, `hasControlCapacity`, `awaitOutbound`).

- [ ] **Step 1: Add the failing test for the new wiring**

Add to `TcpTransportTest` (a modification of existing tests is allowed here because the test proves the adoption; the assertion itself must not weaken):

```java
@Test
void stillRejectsNonMembersAfterAdoption() throws Exception {
    try (TcpTransport transport = new TcpTransport("a", 0)) {
        transport.start();
        try (Socket stranger = new Socket("127.0.0.1", transport.port())) {
            stranger.setSoTimeout(2_000);
            DataOutputStream out = new DataOutputStream(stranger.getOutputStream());
            out.writeInt(...); // a HELLO frame for node "ghost"
            out.flush();
            assertEquals(-1, stranger.getInputStream().read());
        }
    }
}
```

Encode the HELLO frame with `Codec` exactly as `TcpTransportTest.aMalformedHandshakeClosesOnlyThatSocket` already does; reuse that helper.

- [ ] **Step 2: Run the whole transport suite to see the baseline**

Run: `.\mvnw.cmd test -Dtest=TcpTransportTest`
Expected: PASS before the change (this is the baseline the adoption must keep).

- [ ] **Step 3: Replace the accept side**

In `start()`: build `SocketServerConfig` with `port(requestedPort)`, `maxConnections(maxInboundConnections)`, `maxConnectionsRetryCount(0)`, `readTimeout(HANDSHAKE_TIMEOUT_MS)` and `events` bridging to `System.Logger` at the same levels the class logs today; start a `SocketServer` with an inner `ConnectionHandler` that performs the current `handshake(...)` logic and then `startReader(peerId, session)`. Delete `acceptLoop`, `serveAccepted`, `openInbound`, the `ServerSocket` field, and the `countsAgainstInbound` bookkeeping. `close()` calls `server.stop(Duration.ofSeconds(5))` before closing sessions. `startReader` keeps platform daemon threads (§3.2 of the spec); the handler must let `EOFException`/`SocketTimeoutException` escape so the reason is truthful — but the reader loop itself keeps its current catch behaviour, since it is not the library's handler.

- [ ] **Step 4: Run the transport suite and the full suite**

Run: `.\mvnw.cmd test -Dtest=TcpTransportTest`
Expected: PASS (all existing tests, including `capsInboundConnections`, unchanged).

Run: `.\mvnw.cmd test`
Expected: PASS, same count as before plus the new socket tests.

- [ ] **Step 5: Prove the class shrank**

Run: `(Get-Content src/main/java/org/openmesh/vm/transport/TcpTransport.java).Count`
Expected: fewer lines than before the change (record both numbers in `tasks/plan.md`).

- [ ] **Step 6: Commit**

```bash
git commit -am "refactor(transport): accept connections through the socket library"
```

---

### Task 10: Spec, plan, and README sync

**Files:**
- Modify: `docs/specs/SPEC-openmesh-vm.md` §3.1, §3.2, §4, §6
- Modify: `tasks/plan.md`
- Modify: `tasks/todo.md`
- Modify: `README.md` (one embedding example)
- Modify: `docs/superpowers/specs/2026-12-01-socket-library-design.md` (status → approved)

- [ ] **Step 1: Update the spec**

§3.2: accept, inbound accounting, listener lifecycle, limits, and drain are owned by `org.openmesh.vm.socket`; the transport keeps `HELLO`, session arbitration, per-peer readers/writers, queues, and the write watchdog. New §3.3 "Socket layer" with the public types and the no-VM-imports rule. §4: unchanged "no third-party runtime dependency", plus one line that the socket package is first-party and dependency-free. §6: add the package to the structure.

- [ ] **Step 2: Update the plan and todo**

`tasks/plan.md`: add a phase entry for the socket layer with the verification command and the measured line counts. `tasks/todo.md`: add Phase 10 with the tasks above marked done.

- [ ] **Step 3: Add the README example**

A runnable snippet: `SocketServer.start(config, handler)`, one echo connection, `stop`. It must compile against the package as shipped.

- [ ] **Step 4: Verify**

Run: `.\mvnw.cmd test`
Expected: PASS, and the count recorded in `tasks/plan.md` matches.

- [ ] **Step 5: Commit**

```bash
git commit -am "docs: document the socket layer and the transport adoption"
```
