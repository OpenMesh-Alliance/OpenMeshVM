package org.openmesh.vm.socket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A dependency-free socket server: listener lifecycle, admission limits, timeouts, drain, and
 * events. The application supplies the protocol through a {@link ConnectionHandler}.
 *
 * <p>One server owns one listener. See {@code docs/superpowers/specs/2026-12-01-socket-library-design.md}.</p>
 */
public final class SocketServer implements AutoCloseable {

    private final SocketServerConfig config;
    private final ConnectionHandler handler;
    private final Transport transport;
    private final ConnectionRegistry registry = new ConnectionRegistry();
    private final Set<Thread> connectionThreads = ConcurrentHashMap.newKeySet();
    private final Set<Thread> admissionThreads = ConcurrentHashMap.newKeySet();
    private final Semaphore admissionSlots;
    private final AtomicReference<ServerStatus> status = new AtomicReference<>(ServerStatus.NEW);

    private volatile ServerSocket listener;
    private final List<Acceptor> acceptors = new ArrayList<>();
    private final List<Thread> acceptorThreads = new ArrayList<>();
    private final Object stopLock = new Object();
    private volatile DrainResult lastResult;

    private SocketServer(SocketServerConfig config, ConnectionHandler handler,
                         Transport transport, ServerSocket listener) {
        this.config = config;
        this.handler = handler;
        this.transport = transport;
        this.listener = listener;
        this.admissionSlots = new Semaphore(Math.max(1, config.maxConnections()));
    }

    /** Binds the listener and starts accepting; throws when the port cannot be bound. */
    public static SocketServer start(SocketServerConfig config, ConnectionHandler handler) {
        return start(config, handler, new TcpListenerTransport());
    }

    /**
     * Starts with an explicit transport, so an embedder can bring TLS or another socket family
     * without editing the library. The transport binds the configured host/port.
     */
    public static SocketServer start(SocketServerConfig config, ConnectionHandler handler,
                                     Transport transport) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        if (transport == null) {
            throw new IllegalArgumentException("transport must not be null");
        }
        ServerSocket listener;
        try {
            listener = transport.listen(config);
        } catch (IOException e) {
            throw new SocketServerException(
                    "cannot listen on " + config.host() + ":" + config.port(), e);
        }
        SocketServer server = new SocketServer(config, handler, transport, listener);
        try {
            server.startAcceptors();
        } catch (RuntimeException | Error failure) {
            // Do not leave a phantom bound port behind when no acceptor could start.
            transport.close(listener);
            throw new SocketServerException(
                    "cannot start acceptors on " + config.host() + ":" + config.port(), failure);
        }
        server.status.set(ServerStatus.RUNNING);
        config.events().listenerBound(server.listenerInfo());
        return server;
    }

    private void startAcceptors() {
        acceptors.clear();
        acceptorThreads.clear();
        for (int i = 0; i < config.acceptors(); i++) {
            Acceptor acceptor = new Acceptor(this, transport, listener,
                    config.acceptBackoff().toMillis());
            Thread thread = Thread.ofPlatform()
                    .daemon(true)
                    .name("openmesh-socket-accept-" + listener.getLocalPort() + "-" + i)
                    .start(acceptor);
            acceptors.add(acceptor);
            acceptorThreads.add(thread);
        }
    }

    public int port() {
        return listener.getLocalPort();
    }

    public ServerStatus status() {
        return status.get();
    }

    public int activeConnections() {
        return registry.activeCount();
    }

    public ListenerInfo listenerInfo() {
        return transport.sockname(listener);
    }

    public SocketServerConfig config() {
        return config;
    }

    // --- accept side -------------------------------------------------------

    void acceptFailed(IOException cause) {
        config.events().acceptFailed(cause);
    }

    void handleAccepted(Socket socket) {
        if (tryReserve(socket)) {
            try {
                startConnection(socket);
            } catch (RuntimeException | Error failure) {
                registry.release(socket.getInetAddress());
                throw failure;
            }
            return;
        }
        if (!registry.accepting()) {
            // stop() already refused admission; the socket never gets a thread or an event
            closeQuietly(socket);
            return;
        }
        if (!admissionSlots.tryAcquire()) {
            // the admission queue is full: reject without parking another thread
            InetSocketAddress remote = socket.getRemoteSocketAddress() instanceof InetSocketAddress a
                    ? a : null;
            closeQuietly(socket);
            config.events().rejectedOverLimit(remote, 0);
            return;
        }
        Thread thread = Thread.ofPlatform()
                .daemon(true)
                .name("openmesh-socket-admit-" + socket.getRemoteSocketAddress())
                .unstarted(new Admission(this, socket,
                        config.maxConnectionsRetryWait().toMillis(),
                        config.maxConnectionsRetryCount()));
        admissionThreads.add(thread);
        try {
            thread.start();
        } catch (RuntimeException | Error failure) {
            admissionThreads.remove(thread);
            admissionSlots.release();
            closeQuietly(socket);
            throw failure;
        }
    }

    /** The admission thread exits: Stop tracking it and free its queue slot. */
    void admissionFinished() {
        admissionThreads.remove(Thread.currentThread());
        admissionSlots.release();
    }

    /** Closes a throttled socket whose wait was interrupted by {@link #stop}. */
    void abandonAdmission(Socket socket) {
        closeQuietly(socket);
    }

    /** A handoff failed after the reservation: close the socket and give the slot back. */
    void releaseReservation(Socket socket) {
        closeQuietly(socket);
        registry.release(socket.getInetAddress());
    }

    boolean tryReserve(Socket socket) {
        return registry.tryReserve(config.maxConnections(), socket.getInetAddress(),
                config.maxConnectionsPerSource());
    }

    /** Starts the connection thread; the caller already holds a reservation. */
    void startConnection(Socket socket) {
        Runnable body = () -> serve(socket);
        Thread thread = config.connectionThreads() == ThreadMode.VIRTUAL
                ? Thread.ofVirtual().name("openmesh-socket-conn-" + socket.getRemoteSocketAddress())
                        .unstarted(body)
                : Thread.ofPlatform().daemon(true)
                        .name("openmesh-socket-conn-" + socket.getRemoteSocketAddress())
                        .unstarted(body);
        // Register before the body can run: a fast handler would otherwise remove itself first and
        // the add below would leave a finished thread in the set forever.
        connectionThreads.add(thread);
        try {
            thread.start();
        } catch (RuntimeException | Error failure) {
            connectionThreads.remove(thread);
            throw failure;
        }
    }

    /** Visible for the leak regression test: threads currently registered as connection threads. */
    int connectionThreadCount() {
        return connectionThreads.size();
    }

    /** Closes an over-limit socket and reports it; the admission thread called this. */
    void rejectOverLimit(Socket socket, long waitedMillis) {
        InetSocketAddress remote = socket.getRemoteSocketAddress() instanceof InetSocketAddress address
                ? address : null;
        closeQuietly(socket);
        config.events().rejectedOverLimit(remote, waitedMillis);
    }

    private void serve(Socket socket) {
        HandshakeResult handshake = runHandshake(socket);
        if (handshake != null) {
            InetSocketAddress remote = socket.getRemoteSocketAddress()
                    instanceof InetSocketAddress address ? address : null;
            closeQuietly(socket);
            registry.release(socket.getInetAddress());
            connectionThreads.remove(Thread.currentThread());
            config.events().closed(remote, handshake.reason(), handshake.cause());
            return;
        }
        Connection connection;
        try {
            connection = new Connection(socket);
        } catch (Throwable failure) {
            // Any construction failure must release the reservation, including an Error.
            closeQuietly(socket);
            registry.release(socket.getInetAddress());
            connectionThreads.remove(Thread.currentThread());
            if (failure instanceof Error error) {
                throw error;
            }
            return;
        }
        if (!registry.addIfAccepting(connection)) {
            // stop() began between reserve and registration: refuse instead of running a handler
            connection.closeAs(CloseReason.DRAIN_TIMEOUT, null);
            config.events().closed(connection.remote(), CloseReason.DRAIN_TIMEOUT, null);
            registry.release(socket.getInetAddress());
            connectionThreads.remove(Thread.currentThread());
            return;
        }
        CloseReason reason;
        Throwable cause = null;
        try {
            config.events().accepted(connection.remote(), registry.activeCount());
            IOException timeoutFailure = applyReadTimeout(connection);
            if (timeoutFailure != null) {
                reason = CloseReason.IO_ERROR;
                cause = timeoutFailure;
            } else {
                handler.onConnection(connection);
                reason = CloseReason.HANDLER_RETURNED;
            }
        } catch (Exception failure) {
            reason = classify(failure);
            cause = failure;
        }
        connection.markReason(reason, cause);
        connection.closeAs(connection.reason(), null);
        try {
            handler.onClose(connection, connection.reason());
        } catch (RuntimeException ignored) {
            // an application callback must not break the accounting below
        }
        try {
            config.events().closed(connection.remote(), connection.reason(), connection.cause());
        } catch (RuntimeException ignored) {
            // an application callback must not break the accounting below
        }
        registry.remove(connection);
        registry.release(socket.getInetAddress());
        connectionThreads.remove(Thread.currentThread());
    }

    private static CloseReason classify(Throwable failure) {
        if (failure instanceof java.io.EOFException) {
            return CloseReason.PEER_CLOSED;
        }
        if (failure instanceof java.net.SocketTimeoutException) {
            return CloseReason.TIMEOUT;
        }
        if (failure instanceof IOException) {
            return CloseReason.IO_ERROR;
        }
        return CloseReason.HANDLER_FAILED;
    }

    private IOException applyReadTimeout(Connection connection) {
        long millis = config.readTimeout().toMillis();
        try {
            connection.socket().setSoTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(0, millis)));
            return null;
        } catch (IOException failure) {
            // A connection without the timeout would be unbounded and unobservable: refuse it.
            return millis <= 0 ? null : failure;
        }
    }

    /**
     * Runs the transport's optional negotiation with the socket's timeout set from
     * {@link SocketServerConfig#handshakeTimeout()}; returns the failure or {@code null}.
     */
    private HandshakeResult runHandshake(Socket socket) {
        long millis = config.handshakeTimeout().toMillis();
        try {
            if (millis > 0) {
                socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, millis));
            }
        } catch (IOException failure) {
            // The socket cannot even be bounded; that is a connection I/O failure, not a timeout.
            return new HandshakeResult(CloseReason.IO_ERROR, failure);
        }
        try {
            transport.handshake(socket);
            return null;
        } catch (IOException failure) {
            return new HandshakeResult(CloseReason.HANDSHAKE_TIMEOUT, failure);
        }
    }

    private record HandshakeResult(CloseReason reason, Throwable cause) {
    }

    // --- lifecycle ---------------------------------------------------------

    /**
     * Stops accepting new connections; existing connections keep running and are not drained.
     *
     * @throws IllegalStateException when the server is not running
     */
    public void suspend() {
        synchronized (stopLock) {
            ServerStatus current = status.get();
            if (current != ServerStatus.RUNNING) {
                throw new IllegalStateException("cannot suspend a server that is " + current);
            }
            status.set(ServerStatus.SUSPENDED);
            for (Acceptor acceptor : acceptors) {
                acceptor.stop();
            }
            transport.close(listener);
            for (Thread thread : acceptorThreads) {
                joinQuietly(thread, 200);
            }
            config.events().suspended();
        }
    }

    /**
     * Accepts connections again, rebinding the configured address. With a fixed port this is the
     * same port; with port 0 it may be a new one, reported by {@link #port()}.
     *
     * @throws IllegalStateException when the server is not suspended
     */
    public void resume() {
        synchronized (stopLock) {
            ServerStatus current = status.get();
            if (current != ServerStatus.SUSPENDED) {
                throw new IllegalStateException("cannot resume a server that is " + current);
            }
            try {
                listener = transport.listen(config);
            } catch (IOException e) {
                throw new SocketServerException("cannot rebind " + config.host() + ":" + config.port(), e);
            }
            startAcceptors();
            status.set(ServerStatus.RUNNING);
            config.events().listenerBound(listenerInfo());
            config.events().resumed();
        }
    }

    // --- shutdown ----------------------------------------------------------

    /**
     * Closes the listener, drains active connections until the deadline, cuts the rest, and joins
     * the handler threads before returning.
     *
     * <p>Quiescent when the grace suffices: after this returns with zero
     * {@link DrainResult#stuckThreads()}, no handler thread runs and no connection is usable. A
     * handler that ignores the cut past the grace is reported in the result, and the status stays
     * {@link ServerStatus#STOPPING} so a caller does not free memory the survivor can still touch.
     * Idempotent.</p>
     */
    public DrainResult stop(Duration grace) {
        synchronized (stopLock) {
            DrainResult previous = lastResult;
            if (previous != null) {
                return previous;
            }
            status.set(ServerStatus.STOPPING);
            registry.stopAccepting();
            long graceNanos = grace == null ? 0 : Math.max(0, grace.toNanos());
            for (Acceptor acceptor : acceptors) {
                acceptor.stop();
            }
            transport.close(listener);
            for (Thread thread : acceptorThreads) {
                joinQuietly(thread, 200);
            }
            for (Thread thread : List.copyOf(admissionThreads)) {
                thread.interrupt();
            }
            joinAll(admissionThreads, System.nanoTime() + graceNanos);
            config.events().draining(registry.activeCount());
            boolean drained = registry.awaitEmpty(System.nanoTime() + graceNanos);
            int cut = drained ? 0 : registry.closeAll(CloseReason.DRAIN_TIMEOUT);
            // One deadline bounds the whole join phase, so N slow handlers cannot multiply the wait.
            int stuck = joinAll(connectionThreads, System.nanoTime() + graceNanos);
            boolean finished = drained && stuck == 0;
            DrainResult result = new DrainResult(finished, cut, stuck);
            lastResult = result;
            if (stuck == 0) {
                status.set(ServerStatus.STOPPED);
            }
            config.events().drained(finished, cut, stuck);
            return result;
        }
    }

    @Override
    public void close() {
        stop(Duration.ZERO);
    }

    private static void joinQuietly(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Joins every thread against one shared deadline; returns how many were still alive. */
    private static int joinAll(Set<Thread> threads, long deadlineNanos) {
        int stuck = 0;
        for (Thread thread : List.copyOf(threads)) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos > 0) {
                joinQuietly(thread, Math.max(1, remainingNanos / 1_000_000L));
            }
            if (thread.isAlive()) {
                stuck++;
            }
        }
        return stuck;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }
}
