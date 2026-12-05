package org.openmesh.vm.transport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.openmesh.vm.socket.CloseReason;
import org.openmesh.vm.socket.Connection;
import org.openmesh.vm.socket.DrainResult;
import org.openmesh.vm.socket.ServerEvents;
import org.openmesh.vm.socket.SocketServer;
import org.openmesh.vm.socket.SocketServerConfig;
import org.openmesh.vm.transport.Transport.Envelope;

/**
 * Length-prefixed TCP transport with a HELLO handshake on every connection.
 *
 * <p>Connections are symmetric: both sides send HELLO first, so an accepted socket and an
 * outgoing socket learn the same peer identity. The first frame is never delivered to the
 * message handler.</p>
 */
public final class TcpTransport implements Transport {

    private static final System.Logger LOG = System.getLogger(TcpTransport.class.getName());
    private static final int HANDSHAKE_TIMEOUT_MS = 5_000;
    private static final int HANDSHAKE_MAX_FRAME_BYTES = 4_096;
    private static final int CONNECT_TIMEOUT_MS = 2_000;
    private static final int MAX_OUTBOUND_FRAMES = 4_096;
    private static final int MAX_CONTROL_FRAMES = 1_024;
    /** Control frames served back to back before one queued data frame gets a turn. */
    private static final int MAX_CONTROL_BURST = 32;
    /** Retained bytes per peer for bulk data; control has its own budget so a data backlog
     * can never starve acknowledgements or replies. */
    private static final long MAX_DATA_BYTES = 48L * 1024 * 1024;
    private static final long MAX_CONTROL_BYTES = 16L * 1024 * 1024;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final long WRITE_TIMEOUT_NANOS = 5_000_000_000L;
    /** Test hook: shrink the read timeout (default 30 s). */
    void readTimeoutNanos(long nanos) {
        this.readTimeoutNanos = Math.max(1, nanos);
    }

    private volatile long readTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS);
    private volatile long writeTimeoutNanos = WRITE_TIMEOUT_NANOS;
    private static final long WRITE_WATCHDOG_INTERVAL_MS = 250;
    /** At most one accept/rejection warning per window; the rest are counted, not printed. */
    private static final long LOG_THROTTLE_NANOS = TimeUnit.SECONDS.toNanos(5);
    /** Longest accepted node id; also caps what a rejected handshake can put in a log line. */
    public static final int MAX_NODE_ID_LENGTH = 128;
    private static final int DISPLAY_ID_LENGTH = 64;

    private final String selfId;
    private final int requestedPort;
    private volatile String bindHost = "127.0.0.1";
    private volatile int maxInboundConnections = 1_024;
    private final Map<String, InetSocketAddress> peers = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final java.util.Set<String> allowedIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Object> connectLocks = new ConcurrentHashMap<>();
    private final Map<String, Object> sessionLocks = new ConcurrentHashMap<>();
    private final Map<String, OutboundQueue> outbound = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicLong droppedFrames =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong inboundRejections =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong acceptFailures =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastDropWarnNanos =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastHeartbeatFailureLogNanos =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastAcceptFailureLogNanos =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong suppressedAcceptFailures =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastRejectionLogNanos =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong suppressedRejections =
            new java.util.concurrent.atomic.AtomicLong();

    private volatile SocketServer socketServer;
    private volatile DrainResult lastDrain;
    private volatile CloseReason lastCloseReason;
    private volatile Consumer<Envelope> messageHandler = envelope -> {
    };
    private volatile Consumer<String> disconnectHandler = nodeId -> {
    };
    private volatile Consumer<String> readProgressHandler = nodeId -> {
    };
    private volatile Consumer<String> connectHandler = nodeId -> {
    };

    public TcpTransport(String selfId, int port) {
        if (!validNodeId(selfId)) {
            throw new IllegalArgumentException("selfId must be 1-" + MAX_NODE_ID_LENGTH
                    + " characters without control characters");
        }
        this.selfId = selfId;
        this.requestedPort = port;
        this.allowedIds.add(selfId);
    }

    public TcpTransport addPeer(String nodeId, String host, int port) {
        if (!validNodeId(nodeId)) {
            throw new IllegalArgumentException("peer id must be 1-" + MAX_NODE_ID_LENGTH
                    + " characters without control characters");
        }
        peers.put(nodeId, new InetSocketAddress(host, port));
        allowedIds.add(nodeId);
        return this;
    }

    /** Total frames currently waiting in all per-peer outbound queues. */
    public int outboundQueueDepth() {
        int depth = 0;
        for (OutboundQueue queue : outbound.values()) {
            depth += queue.queue.size() + queue.control.size() + queue.priority.size();
        }
        return depth;
    }

    /** Frames dropped because an outbound queue was full or a write failed. */
    public long droppedFrames() {
        return droppedFrames.get();
    }

    /** Inbound connections refused because the node was at its connection limit. */
    public long inboundRejections() {
        return inboundRejections.get();
    }

    /** Accept-loop failures observed by the socket layer. */
    public long acceptFailures() {
        return acceptFailures.get();
    }

    /** Retained bytes currently queued across all peers (diagnostic). */
    public long outboundQueuedBytes() {
        long bytes = 0;
        for (OutboundQueue queue : outbound.values()) {
            synchronized (queue) {
                bytes += queue.dataBytes + queue.controlBytes + queue.writingBytes;
            }
        }
        return bytes;
    }

    /** Diagnostic view of the current sessions, one per connected peer. */
    public List<SessionInfo> sessions() {
        List<SessionInfo> info = new java.util.ArrayList<>();
        for (Map.Entry<String, Session> entry : sessions.entrySet()) {
            Session session = entry.getValue();
            info.add(new SessionInfo(entry.getKey(), session.initiator(),
                    session.socket.getLocalPort(), session.socket.getPort(), session.closed()));
        }
        return List.copyOf(info);
    }

    /** One established session as seen by the transport; used by connection diagnostics. */
    public record SessionInfo(String peerId, String initiator, int localPort, int remotePort,
                              boolean closed) {
    }

    /** Caps concurrent inbound TCP connections; excess accepts are closed immediately. */
    public TcpTransport maxInboundConnections(int connections) {
        if (connections < 1) {
            throw new IllegalArgumentException("maxInboundConnections must be positive");
        }
        this.maxInboundConnections = connections;
        return this;
    }

    /** Sets the listener address before {@link #start()}; defaults to loopback. */
    public TcpTransport bindAddress(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("bind host must not be blank");
        }
        if (running.get()) {
            throw new IllegalStateException("bindAddress must be set before start()");
        }
        this.bindHost = host;
        return this;
    }

    /** The address the listener will bind, or the default loopback. */
    public String bindHost() {
        return bindHost;
    }

    /** Test hook: shrink the no-progress write timeout (default 5 s). */
    void writeTimeoutNanos(long nanos) {
        this.writeTimeoutNanos = Math.max(1, nanos);
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("transport already started");
        }
        try {
            socketServer = SocketServer.start(SocketServerConfig.builder()
                    .port(requestedPort)
                    // Loopback by default; a multi-host cluster opts into a wider bind.
                    .host(bindHost)
                    .maxConnections(maxInboundConnections)
                    .maxConnectionsRetryCount(0)
                    // One inbound socket blocks its whole connection thread. A virtual thread
                    // keeps that cheap (no per-socket MB-scale stack), which is the point of the
                    // mode the design reserves for a single whole-connection handler.
                    .connectionThreads(org.openmesh.vm.socket.ThreadMode.VIRTUAL)
                    .readTimeout(java.time.Duration.ofMillis(HANDSHAKE_TIMEOUT_MS))
                    .events(inboundEvents())
                    .build(), this::acceptInbound);
        } catch (RuntimeException e) {
            running.set(false);
            throw new IllegalStateException("cannot bind port " + requestedPort, e);
        }
        Thread.ofVirtual()
                .name("openmesh-tcp-" + selfId + "-write-watchdog")
                .start(this::writeWatchdog);
    }

    /**
     * One accepted inbound socket: the library owns the accept side, this transport owns the
     * protocol. After the handshake the library's connection thread runs the reader loop, so the
     * connection lives exactly as long as the session and a quiescent stop joins it.
     */
    private void acceptInbound(Connection connection) throws IOException {
        Handshake handshake;
        try {
            handshake = handshake(connection.socket(), null, null);
        } catch (IOException | RuntimeException e) {
            if (running.get()) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] inbound handshake rejected: " + e.getMessage());
            }
            connection.close();
            return;
        }
        if (!handshake.owner()) {
            // the competing session won; this socket is redundant
            connection.close();
            return;
        }
        // Let EOF and read-timeout escape: the socket layer turns them into PEER_CLOSED/TIMEOUT.
        readLoop(handshake.peerId(), handshake.session());
    }

    /** Bridge the socket layer's events to this transport's existing log lines. */
    private ServerEvents inboundEvents() {
        return new ServerEvents() {
            @Override
            public void acceptFailed(IOException cause) {
                acceptFailures.incrementAndGet();
                if (running.get()) {
                    logThrottled(lastAcceptFailureLogNanos, suppressedAcceptFailures,
                            "[" + selfId + "] accept failed: " + cause.getMessage());
                }
            }

            @Override
            public void rejectedOverLimit(InetSocketAddress remote, long waitedMillis) {
                inboundRejections.incrementAndGet();
                logThrottled(lastRejectionLogNanos, suppressedRejections,
                        "[" + selfId + "] rejecting inbound connection from " + remote + " after "
                                + waitedMillis + " ms: limit " + maxInboundConnections + " reached");
            }

            @Override
            public void draining(int activeConnections) {
                // The library cannot unblock a read() itself: close our sessions so their reader
                // loops return and the drain can finish instead of burning the whole grace.
                for (Map.Entry<String, Session> entry : sessions.entrySet()) {
                    closeSession(entry.getKey(), entry.getValue());
                }
            }

            @Override
            public void drained(boolean finished, int cut, int stuckThreads) {
                if (cut > 0 || stuckThreads > 0) {
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] socket drain cut " + cut + " connection(s), "
                                    + stuckThreads + " handler thread(s) still running");
                }
            }

            @Override
            public void closed(InetSocketAddress remote, CloseReason reason, Throwable cause) {
                lastCloseReason = reason;
                if (reason == CloseReason.DRAIN_TIMEOUT) {
                    LOG.log(System.Logger.Level.DEBUG,
                            "[" + selfId + "] inbound connection cut at the drain deadline: "
                                    + remote);
                }
            }
        };
    }

    /**
     * Emits at most one line per {@link #LOG_THROTTLE_NANOS} window and folds the rest into a
     * suppressed count on the next line, so an attacker cannot dictate log volume.
     */
    private void logThrottled(java.util.concurrent.atomic.AtomicLong lastNanos,
                              java.util.concurrent.atomic.AtomicLong suppressed, String message) {
        long now = System.nanoTime();
        long previous = lastNanos.get();
        if (now - previous >= LOG_THROTTLE_NANOS && lastNanos.compareAndSet(previous, now)) {
            long skipped = suppressed.getAndSet(0);
            LOG.log(System.Logger.Level.WARNING,
                    message + (skipped > 0 ? " (" + skipped + " similar suppressed)" : ""));
        } else {
            suppressed.incrementAndGet();
        }
    }

    /**
     * Aborts a session whose writer has been blocked for too long.
     *
     * <p>A blocking {@code Socket} has no write timeout. If the peer stops reading (for example
     * because it kept a different socket after a simultaneous connect), the serial writer would
     * stay parked forever and heartbeat/LEAVE frames behind the large frame would never leave.
     * Closing the session turns that into an ordinary failed frame and lets liveness recover.</p>
     */
    private void writeWatchdog() {
        while (running.get()) {
            try {
                Thread.sleep(WRITE_WATCHDOG_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            for (Map.Entry<String, Session> entry : sessions.entrySet()) {
                Session session = entry.getValue();
                if (session.writeBlockedLongerThan(writeTimeoutNanos)) {
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] write to " + entry.getKey()
                                    + " blocked for more than "
                                    + TimeUnit.NANOSECONDS.toSeconds(writeTimeoutNanos)
                                    + " s; closing the session");
                    closeSession(entry.getKey(), session);
                }
            }
        }
    }

    @Override
    public int port() {
        SocketServer current = socketServer;
        if (current == null) {
            throw new IllegalStateException("transport is not started");
        }
        return current.port();
    }

    @Override
    public void setMessageHandler(Consumer<Envelope> handler) {
        this.messageHandler = handler == null ? envelope -> {
        } : handler;
    }

    @Override
    public void setDisconnectHandler(Consumer<String> handler) {
        this.disconnectHandler = handler == null ? nodeId -> {
        } : handler;
    }

    @Override
    public void setReadProgressHandler(Consumer<String> handler) {
        this.readProgressHandler = handler == null ? nodeId -> {
        } : handler;
    }

    /** Called once whenever a new session for a peer becomes the registered one. */
    public void setConnectHandler(Consumer<String> handler) {
        this.connectHandler = handler == null ? nodeId -> {
        } : handler;
    }

    @Override
    public boolean send(String nodeId, WireMessage message) {
        if (!running.get()) {
            throw new IllegalStateException("transport is not running");
        }
        if (!peers.containsKey(nodeId)) {
            throw new IllegalArgumentException("unknown node: " + nodeId);
        }
        // Never connect or write on the caller's thread. Each peer has one serial writer, so
        // frames stay ordered while heartbeats/actors are not held hostage by a slow socket.
        return outbound.computeIfAbsent(nodeId, OutboundQueue::new).enqueue(message);
    }

    /**
     * Whether a control frame of the given estimated size would be admitted for the peer right
     * now. Callers that must copy a large value to build the frame check this first, so a full
     * control budget does not cause the copy and then drop the reply.
     */
    public boolean hasControlCapacity(String nodeId, long estimatedBytes) {
        OutboundQueue queue = outbound.get(nodeId);
        return queue == null || queue.hasControlCapacity(estimatedBytes);
    }

    /** Waits until all outbound queues are empty and no writer is mid-write. */
    public void awaitOutbound(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (OutboundQueue queue : outbound.values()) {
            queue.awaitIdle(deadline);
        }
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        SocketServer current = socketServer;
        if (current != null) {
            lastDrain = current.stop(java.time.Duration.ofMillis(250));
        }
        for (OutboundQueue queue : outbound.values()) {
            queue.stop();
        }
        outbound.clear();
        for (Map.Entry<String, Session> entry : sessions.entrySet()) {
            closeSession(entry.getKey(), entry.getValue());
        }
        sessions.clear();
    }

    /** Result of the socket layer's drain, for the shutdown path and tests. */
    DrainResult lastDrain() {
        return lastDrain;
    }

    /** Reason the last inbound connection closed, for tests and diagnostics. */
    CloseReason lastCloseReason() {
        return lastCloseReason;
    }

    private Session ensureSession(String nodeId) {
        Session existing = sessions.get(nodeId);
        if (existing != null && !existing.closed()) {
            return existing;
        }
        Object lock = connectLocks.computeIfAbsent(nodeId, ignored -> new Object());
        synchronized (lock) {
            Session current = sessions.get(nodeId);
            if (current != null && !current.closed()) {
                return current;
            }
            InetSocketAddress address = peers.get(nodeId);
            if (address == null) {
                throw new IllegalArgumentException("unknown node: " + nodeId);
            }
            Socket socket = new Socket();
            try {
                socket.setTcpNoDelay(true);
                socket.connect(address, CONNECT_TIMEOUT_MS);
                Handshake handshake = handshake(socket, nodeId, selfId);
                if (handshake.owner()) {
                    startReader(handshake.peerId(), handshake.session());
                }
                return handshake.session();
            } catch (IOException | RuntimeException e) {
                closeQuietly(socket);
                throw new IllegalStateException("cannot connect to node " + nodeId + ": "
                        + e.getMessage(), e);
            }
        }
    }

    private Handshake handshake(Socket socket, String expectedPeer, String initiatorHint)
            throws IOException {
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        long handshakeDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HANDSHAKE_TIMEOUT_MS);
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        Session session = new Session(socket, in, out);
        session.write(new WireMessage.Hello(selfId));

        WireMessage first;
        try {
            first = readFrame(in, () -> {
            }, HANDSHAKE_MAX_FRAME_BYTES, handshakeDeadline);
        } catch (SocketTimeoutException e) {
            closeQuietly(socket);
            throw new IOException("handshake timed out", e);
        } catch (EOFException e) {
            closeQuietly(socket);
            throw new IOException("peer closed during handshake", e);
        }
        if (!(first instanceof WireMessage.Hello hello)) {
            closeQuietly(socket);
            throw new ProtocolException("expected HELLO as the first frame");
        }
        if (!validNodeId(hello.nodeId())) {
            closeQuietly(socket);
            throw new ProtocolException("invalid peer identity in handshake");
        }
        if (hello.protocolVersion() != Codec.PROTOCOL_VERSION) {
            closeQuietly(socket);
            throw new ProtocolException("protocol version " + hello.protocolVersion()
                    + " is not supported (expected " + Codec.PROTOCOL_VERSION + ")");
        }
        if (!allowedIds.contains(hello.nodeId()) || hello.nodeId().equals(selfId)) {
            closeQuietly(socket);
            throw new ProtocolException(
                    "peer " + displayId(hello.nodeId()) + " is not a configured member");
        }
        if (expectedPeer != null && !expectedPeer.equals(hello.nodeId())) {
            closeQuietly(socket);
            throw new ProtocolException(
                    "expected peer " + expectedPeer + ", got " + displayId(hello.nodeId()));
        }
        socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE,
                TimeUnit.NANOSECONDS.toMillis(readTimeoutNanos)));
        String initiator = initiatorHint == null ? hello.nodeId() : initiatorHint;
        session.initiator(initiator);
        Registration registration = register(hello.nodeId(), session, initiator);
        Session effective = registration.session();
        if (effective == session && registration.announce()) {
            connectHandler.accept(hello.nodeId());
        }
        return new Handshake(hello.nodeId(), effective, effective == session);
    }

    /**
     * Two nodes may connect to each other at the same time. Both sides must agree which socket
     * survives, otherwise each side closes the other's connection. The socket initiated by the
     * lexicographically smaller node id wins; the losing socket is closed on both sides.
     *
     * <p>Registration is serialized per peer: the accept thread and the outbound writer may
     * register two sockets concurrently, and a torn read-modify-write could leave each side with
     * a different winner and a peer reading a socket the other side never writes. When both
     * sockets exist, the one initiated by the lexicographically smaller node id wins; when only
     * one exists, both sides use it.</p>
     */
    private Registration register(String peerId, Session candidate, String initiator) {
        Object lock = sessionLocks.computeIfAbsent(peerId, ignored -> new Object());
        synchronized (lock) {
            Session previous = sessions.get(peerId);
            if (previous != null && previous.closed()) {
                sessions.remove(peerId, previous);
                previous = null;
            }
            String preferred = selfId.compareTo(peerId) < 0 ? selfId : peerId;
            if (previous != null && previous != candidate
                    && preferred.equals(previous.initiator())
                    && !preferred.equals(candidate.initiator())) {
                if (LOG.isLoggable(System.Logger.Level.DEBUG)) {
                    LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] session for " + peerId
                            + ": keeping " + previous.initiator() + ", dropping "
                            + candidate.initiator());
                }
                candidate.close();
                return new Registration(previous, false);
            }
            if (LOG.isLoggable(System.Logger.Level.DEBUG)) {
                LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] session for " + peerId
                        + ": keeping " + candidate.initiator() + " (was "
                        + (previous == null ? "none" : previous.initiator()) + ")");
            }
            sessions.put(peerId, candidate);
            // A live session replaced by the preferred initiator is the simultaneous-connect
            // case: both sockets were established at the same time, so there is nothing the new
            // one missed. Notifying again would duplicate the reconnect directory snapshot.
            boolean announce = previous == null || previous.closed();
            if (previous != null && previous != candidate) {
                previous.close();
            }
            return new Registration(candidate, announce);
        }
    }

    private void startReader(String peerId, Session session) {
        Thread.ofPlatform()
                .daemon(true)
                .name("openmesh-tcp-" + selfId + "-reader-" + peerId)
                .start(() -> {
                    try {
                        readLoop(peerId, session);
                    } catch (IOException e) {
                        // Outbound sessions are not owned by the socket layer, so nothing else
                        // classifies this; log it like the old swallow did.
                        if (running.get()) {
                            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] connection to "
                                    + peerId + " ended: " + e.getMessage());
                        }
                    }
                });
    }

    private void readLoop(String peerId, Session session) throws IOException {
        try {
            while (running.get() && !session.closed()) {
                WireMessage message = readFrame(session.in(),
                        () -> readProgressHandler.accept(peerId));
                if (message instanceof WireMessage.Unknown unknown) {
                    LOG.log(System.Logger.Level.DEBUG,
                            "[" + selfId + "] ignoring unknown frame type " + unknown.type() + " from " + peerId);
                    continue;
                }
                messageHandler.accept(new Envelope(peerId, message));
            }
        } catch (SocketTimeoutException | EOFException e) {
            // Not a clean return: the socket layer names the cause PEER_CLOSED or TIMEOUT.
            throw e;
        } catch (ProtocolException e) {
            if (running.get()) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] protocol error from " + peerId + "; closing the session: "
                                + e.getMessage());
            }
        } catch (IOException e) {
            if (running.get()) {
                LOG.log(System.Logger.Level.DEBUG,
                        "[" + selfId + "] connection to " + peerId + " ended: " + e.getMessage());
            }
        } finally {
            boolean removed = sessions.remove(peerId, session);
            session.close();
            if (removed && running.get()) {
                disconnectHandler.accept(peerId);
            }
        }
    }

    private void closeSession(String nodeId, Session session) {
        sessions.remove(nodeId, session);
        session.close();
    }

    /** Test/admin hook: close the socket but leave the transport running. */
    public void dropConnection(String nodeId) {
        Session session = sessions.get(nodeId);
        if (session != null) {
            session.close();
        }
    }

    static WireMessage readFrame(DataInputStream in, Runnable onProgress) throws IOException {
        return readFrame(in, onProgress, Codec.MAX_BYTES);
    }

    /**
     * Reads one frame, rejecting a declared length above {@code maxLength} before allocating the
     * payload. The handshake uses a small bound: its identity is authenticated only afterwards,
     * so an unauthenticated peer must not be able to make the node read or decode 16 MiB.
     */
    static WireMessage readFrame(DataInputStream in, Runnable onProgress, int maxLength)
            throws IOException {
        return readFrame(in, onProgress, maxLength, Long.MAX_VALUE);
    }

    /**
     * Same as {@link #readFrame(DataInputStream, Runnable, int)} with a wall-clock deadline. The
     * per-read socket timeout alone lets a peer that sends one byte per timeout hold a handshake
     * slot for hours; the deadline bounds the whole frame.
     */
    static WireMessage readFrame(DataInputStream in, Runnable onProgress, int maxLength,
                                 long deadlineNanos) throws IOException {
        checkDeadline(deadlineNanos);
        int length = in.readInt();
        if (length <= 0 || length > maxLength) {
            throw new ProtocolException("invalid frame length: " + length
                    + " (maximum " + maxLength + ")");
        }
        // Grow only as bytes actually arrive: a peer that declares 16 MiB and sends nothing
        // must not be able to pin 16 MiB per connection.
        byte[] payload = new byte[Math.min(length, 4_096)];
        int offset = 0;
        while (offset < length) {
            checkDeadline(deadlineNanos);
            if (offset == payload.length) {
                payload = Arrays.copyOf(payload, Math.min(length, payload.length * 2));
            }
            int read = in.read(payload, offset, Math.min(payload.length - offset, length - offset));
            if (read < 0) {
                throw new EOFException("peer closed mid-frame");
            }
            offset += read;
            onProgress.run();
        }
        return Codec.decode(payload);
    }

    private static void checkDeadline(long deadlineNanos) throws SocketTimeoutException {
        if (System.nanoTime() > deadlineNanos) {
            throw new SocketTimeoutException("frame deadline exceeded");
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    /** A peer identity must be short, non-blank, and free of control characters. */
    public static boolean validNodeId(String nodeId) {
        if (nodeId == null || nodeId.isBlank() || nodeId.length() > MAX_NODE_ID_LENGTH) {
            return false;
        }
        for (int i = 0; i < nodeId.length(); i++) {
            char c = nodeId.charAt(i);
            if (isLogBreaking(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * C0/C1 controls and the Unicode line/paragraph separators can forge or split a log line.
     * {@link Character#isISOControl(char)} covers U+0000-U+001F and U+007F-U+009F.
     */
    private static boolean isLogBreaking(char c) {
        return Character.isISOControl(c) || c == '\u2028' || c == '\u2029';
    }

    /**
     * Bounded, single-line rendering of an untrusted identity for logs.
     *
     * <p>Never log the decoded frame or the raw id: an unauthenticated client controls both the
     * length and the content, including newlines that would forge log records.</p>
     */
    public static String displayId(String nodeId) {
        if (nodeId == null) {
            return "<null>";
        }
        int end = Math.min(nodeId.length(), DISPLAY_ID_LENGTH);
        StringBuilder out = new StringBuilder(end + 3);
        for (int i = 0; i < end; i++) {
            char c = nodeId.charAt(i);
            out.append(isLogBreaking(c) ? '?' : c);
        }
        if (nodeId.length() > end) {
            out.append("...");
        }
        return out.toString();
    }

    private record Registration(Session session, boolean announce) {
    }

    private record Handshake(String peerId, Session session, boolean owner) {
    }

    /** Outbound classes: liveness is never dropped behind work, control goes before bulk data. */
    private enum OutboundClass {
        LIVENESS("liveness"), CONTROL("control"), DATA("data");

        private final String label;

        OutboundClass(String label) {
            this.label = label;
        }
    }

    /**
     * Bulk data keeps wire order with other bulk data. A flush request deliberately stays on the
     * data queue: it is a barrier and must not overtake a tell the same peer sent just before it.
     * Its reply is a control frame so the caller gets it ahead of a tell burst. Health requests
     * and replies are control too, so a busy mailbox or tell burst cannot delay the answer.
     */
    static boolean orderedWithTells(WireMessage message) {
        return outboundClass(message) == OutboundClass.DATA;
    }

    private static OutboundClass outboundClass(WireMessage message) {
        if (message instanceof WireMessage.Heartbeat || message instanceof WireMessage.Leave) {
            return OutboundClass.LIVENESS;
        }
        if (message instanceof WireMessage.Query || message instanceof WireMessage.QueryReply
                || message instanceof WireMessage.Move || message instanceof WireMessage.MoveReply
                || message instanceof WireMessage.FlushReply
                || message instanceof WireMessage.HealthRequest
                || message instanceof WireMessage.HealthReply
                || message instanceof WireMessage.AskReply
                || message instanceof WireMessage.DeleteReply
                || message instanceof WireMessage.TellAck || message instanceof WireMessage.StateAck
                || message instanceof WireMessage.TransferAck
                || message instanceof WireMessage.MailboxPushAck) {
            return OutboundClass.CONTROL;
        }
        return OutboundClass.DATA;
    }

    private final class OutboundQueue {

        private final String peerId;
        private final BlockingQueue<OutboundFrame> queue =
                new LinkedBlockingQueue<>(MAX_OUTBOUND_FRAMES);
        private final BlockingQueue<OutboundFrame> control =
                new LinkedBlockingQueue<>(MAX_CONTROL_FRAMES);
        private final BlockingQueue<OutboundFrame> priority =
                new LinkedBlockingQueue<>(256);
        private final Thread worker;
        private final Object signal = new Object();
        private int inFlight;
        private int controlBurst;
        private long dataBytes;
        private long controlBytes;
        /** Bytes of the single frame currently being written; still retained until it returns. */
        private long writingBytes;
        /** Portion of {@code writingBytes} that is a control frame. */
        private long writingControlBytes;

        private OutboundQueue(String peerId) {            this.peerId = peerId;
            this.worker = Thread.ofPlatform()
                    .daemon(true)
                    .name("openmesh-tcp-" + selfId + "-out-" + peerId)
                    .start(this::run);
        }

        private boolean hasControlCapacity(long bytes) {
            synchronized (this) {
                return control.size() < MAX_CONTROL_FRAMES
                        && controlBytes + writingControlBytes + bytes <= MAX_CONTROL_BYTES;
            }
        }

        private boolean enqueue(WireMessage message) {            OutboundClass kind = outboundClass(message);
            // Liveness frames are tiny and must never be blocked by a full byte budget.
            long bytes = kind == OutboundClass.LIVENESS ? 0 : WireSize.estimate(message);
            OutboundFrame frame = new OutboundFrame(message, bytes, kind);
            BlockingQueue<OutboundFrame> target = switch (kind) {
                case LIVENESS -> priority;
                case CONTROL -> control;
                case DATA -> queue;
            };
            synchronized (this) {
                boolean overBudget = switch (kind) {
                    case LIVENESS -> false;
                    case CONTROL -> controlBytes + bytes > MAX_CONTROL_BYTES;
                    case DATA -> dataBytes + bytes > MAX_DATA_BYTES;
                };
                if (overBudget || !target.offer(frame)) {
                    drop(message, kind);
                    return false;
                }
                if (kind == OutboundClass.CONTROL) {
                    controlBytes += bytes;
                } else {
                    dataBytes += bytes;
                }
            }
            // Wake the writer immediately: it may be parked on the empty data queue, and a
            // liveness/control frame must not wait for the data poll timeout.
            synchronized (signal) {
                signal.notifyAll();
            }
            return true;
        }

        private void drop(WireMessage message, OutboundClass kind) {
            droppedFrames.incrementAndGet();
            long now = System.nanoTime();
            long previous = lastDropWarnNanos.get();
            if (now - previous > 1_000_000_000L
                    && lastDropWarnNanos.compareAndSet(previous, now)) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] outbound " + kind.label + " queue for " + peerId
                                + " is full; dropping "
                                + message.getClass().getSimpleName() + " frames");
            }
        }

        private void run() {
            while (running.get()) {
                OutboundFrame frame = priority.poll();
                if (frame == null) {
                    // Control is normally preferred over bulk data (PERF-016), but an absolute
                    // preference lets a peer that sustains small control frames starve its own
                    // state syncs, transfers, and flush barriers. After a bounded burst, serve
                    // one data frame if any is queued.
                    boolean preferData = controlBurst >= MAX_CONTROL_BURST;
                    frame = preferData ? queue.poll() : control.poll();
                    if (frame == null) {
                        frame = preferData ? control.poll() : queue.poll();
                    }
                }
                if (frame == null) {
                    // Nothing queued: wait for a signal (or a bounded timeout so a stopped
                    // transport is noticed). Re-check inside the lock to avoid a lost wakeup.
                    synchronized (signal) {
                        if (priority.isEmpty() && control.isEmpty() && queue.isEmpty()) {
                            try {
                                signal.wait(200);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    }
                    continue;
                }
                synchronized (this) {
                    if (frame.kind == OutboundClass.CONTROL) {
                        controlBytes -= frame.bytes;
                        writingControlBytes += frame.bytes;
                        controlBurst++;
                    } else if (frame.kind == OutboundClass.DATA) {
                        dataBytes -= frame.bytes;
                        controlBurst = 0;
                    }
                    writingBytes += frame.bytes;
                    inFlight++;
                }
                Session session = null;
                try {
                    session = ensureSession(peerId);
                    session.write(frame.message);
                } catch (ProtocolException e) {
                    // A local encoding failure (for example a frame over the wire limit) says
                    // nothing about the peer; close the session only for I/O failures.
                    droppedFrames.incrementAndGet();
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] cannot encode "
                                    + frame.message.getClass().getSimpleName() + " for " + peerId
                                    + "; dropping the frame: " + e.getMessage());
                } catch (IOException | RuntimeException e) {
                    droppedFrames.incrementAndGet();
                    if (session != null) {
                        closeSession(peerId, session);
                    }
                    if (frame.message instanceof WireMessage.Heartbeat) {
                        // Heartbeats fail every tick while a peer is down; log at most once/s.
                        long now = System.nanoTime();
                        long previous = lastHeartbeatFailureLogNanos.get();
                        if (now - previous > 1_000_000_000L
                                && lastHeartbeatFailureLogNanos.compareAndSet(previous, now)) {
                            LOG.log(System.Logger.Level.DEBUG,
                                    "[" + selfId + "] heartbeat send to " + peerId + " failed: "
                                            + e.getMessage());
                        }
                    } else {
                        LOG.log(System.Logger.Level.WARNING, "[" + selfId + "] send of "
                                + frame.message.getClass().getSimpleName() + " to "
                                + peerId + " failed: " + e.getMessage());
                    }
                } finally {
                    synchronized (this) {
                        writingBytes -= frame.bytes;
                        if (frame.kind == OutboundClass.CONTROL) {
                            writingControlBytes -= frame.bytes;
                        }
                        inFlight--;
                        notifyAll();
                    }
                }
            }
        }

        private synchronized void awaitIdle(long deadlineNanos) {
            while ((!queue.isEmpty() || !control.isEmpty() || !priority.isEmpty()
                    || inFlight > 0)
                    && System.nanoTime() < deadlineNanos) {
                long remainingMs = Math.max(1,
                        (deadlineNanos - System.nanoTime()) / 1_000_000L);
                try {
                    wait(Math.min(remainingMs, 50));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        private void stop() {
            worker.interrupt();
            queue.clear();
            control.clear();
            priority.clear();
            synchronized (this) {
                dataBytes = 0;
                controlBytes = 0;
            }
        }
    }

    private record OutboundFrame(WireMessage message, long bytes, OutboundClass kind) {
    }

    private static final class Session {

        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;
        private volatile String initiator = "";
        private volatile boolean writing;
        private volatile long writeProgressNanos;

        private Session(Socket socket, DataInputStream in, DataOutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        private void initiator(String nodeId) {
            this.initiator = nodeId;
        }

        private String initiator() {
            return initiator;
        }

        private DataInputStream in() {
            return in;
        }

        private synchronized void write(WireMessage message) throws IOException {
            writing = true;
            writeProgressNanos = System.nanoTime();
            try {
                Codec.writeFrame(out, message,
                        () -> writeProgressNanos = System.nanoTime());
            } finally {
                writing = false;
            }
        }

        private boolean writeBlockedLongerThan(long nanos) {
            return writing && System.nanoTime() - writeProgressNanos > nanos;
        }

        private boolean closed() {
            return socket.isClosed();
        }

        private void close() {
            closeQuietly(socket);
        }
    }
}
