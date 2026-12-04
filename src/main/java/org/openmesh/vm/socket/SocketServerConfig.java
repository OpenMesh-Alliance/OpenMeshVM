package org.openmesh.vm.socket;

import java.time.Duration;

/**
 * Immutable configuration for one {@link SocketServer}.
 *
 * <p>Defaults are the values the design pins: one acceptor, 1,024 connections server-wide, five
 * retries of one second, a 30 s read timeout, a 5 s handshake timeout (only transports that
 * implement a handshake use it), a 100 ms accept backoff, platform connection threads, and a
 * loopback host. Binding every interface is an explicit {@code host("0.0.0.0")}.</p>
 */
public final class SocketServerConfig {

    private final int port;
    private final String host;
    private final int acceptors;
    private final int maxConnections;
    private final int maxConnectionsPerSource;
    private final Duration maxConnectionsRetryWait;
    private final int maxConnectionsRetryCount;
    private final Duration readTimeout;
    private final Duration handshakeTimeout;
    private final Duration acceptBackoff;
    private final ThreadMode connectionThreads;
    private final ServerEvents events;

    private SocketServerConfig(Builder builder) {
        this.port = builder.port;
        this.host = builder.host;
        this.acceptors = builder.acceptors;
        this.maxConnections = builder.maxConnections;
        this.maxConnectionsPerSource = builder.maxConnectionsPerSource;
        this.maxConnectionsRetryWait = builder.maxConnectionsRetryWait;
        this.maxConnectionsRetryCount = builder.maxConnectionsRetryCount;
        this.readTimeout = builder.readTimeout;
        this.handshakeTimeout = builder.handshakeTimeout;
        this.acceptBackoff = builder.acceptBackoff;
        this.connectionThreads = builder.connectionThreads;
        this.events = builder.events;
    }

    public static Builder builder() {
        return new Builder();
    }

    public int port() {
        return port;
    }

    public String host() {
        return host;
    }

    public int acceptors() {
        return acceptors;
    }

    public int maxConnections() {
        return maxConnections;
    }

    /** Upper bound on concurrent connections from one remote address. */
    public int maxConnectionsPerSource() {
        return maxConnectionsPerSource;
    }

    public Duration maxConnectionsRetryWait() {
        return maxConnectionsRetryWait;
    }

    public int maxConnectionsRetryCount() {
        return maxConnectionsRetryCount;
    }

    public Duration readTimeout() {
        return readTimeout;
    }

    public Duration handshakeTimeout() {
        return handshakeTimeout;
    }

    public Duration acceptBackoff() {
        return acceptBackoff;
    }

    public ThreadMode connectionThreads() {
        return connectionThreads;
    }

    public ServerEvents events() {
        return events;
    }

    /** Mutable builder; {@link #build()} validates and freezes. */
    public static final class Builder {

        private int port;
        private String host = "127.0.0.1";
        private int acceptors = 1;
        private int maxConnections = 1_024;
        private int maxConnectionsPerSource = 64;
        private Duration maxConnectionsRetryWait = Duration.ofSeconds(1);
        private int maxConnectionsRetryCount = 5;
        private Duration readTimeout = Duration.ofSeconds(30);
        private Duration handshakeTimeout = Duration.ofSeconds(5);
        private Duration acceptBackoff = Duration.ofMillis(100);
        private ThreadMode connectionThreads = ThreadMode.PLATFORM;
        private ServerEvents events = ServerEvents.NOOP;

        public Builder port(int value) {
            this.port = value;
            return this;
        }

        public Builder host(String value) {
            this.host = value;
            return this;
        }

        public Builder acceptors(int value) {
            this.acceptors = value;
            return this;
        }

        public Builder maxConnections(int value) {
            this.maxConnections = value;
            return this;
        }

        public Builder maxConnectionsPerSource(int value) {
            this.maxConnectionsPerSource = value;
            return this;
        }

        public Builder maxConnectionsRetryWait(Duration value) {
            this.maxConnectionsRetryWait = value;
            return this;
        }

        public Builder maxConnectionsRetryCount(int value) {
            this.maxConnectionsRetryCount = value;
            return this;
        }

        public Builder readTimeout(Duration value) {
            this.readTimeout = value;
            return this;
        }

        public Builder handshakeTimeout(Duration value) {
            this.handshakeTimeout = value;
            return this;
        }

        public Builder acceptBackoff(Duration value) {
            this.acceptBackoff = value;
            return this;
        }

        public Builder connectionThreads(ThreadMode value) {
            this.connectionThreads = value;
            return this;
        }

        public Builder events(ServerEvents value) {
            this.events = value == null ? ServerEvents.NOOP : value;
            return this;
        }

        public SocketServerConfig build() {
            require(port >= 0 && port <= 65_535, "port must be 0-65535");
            require(host != null && !host.isBlank(), "host must not be blank");
            require(acceptors >= 1 && acceptors <= 64, "acceptors must be 1-64");
            require(maxConnections >= 1, "maxConnections must be positive");
            require(maxConnectionsPerSource >= 1, "maxConnectionsPerSource must be positive");
            require(maxConnectionsRetryCount >= 0, "maxConnectionsRetryCount must not be negative");
            requirePositiveOrZero(maxConnectionsRetryWait, "maxConnectionsRetryWait");
            requirePositiveOrZero(readTimeout, "readTimeout");
            requirePositiveOrZero(handshakeTimeout, "handshakeTimeout");
            requirePositiveOrZero(acceptBackoff, "acceptBackoff");
            require(connectionThreads != null, "connectionThreads must not be null");
            return new SocketServerConfig(this);
        }

        private static void require(boolean condition, String message) {
            if (!condition) {
                throw new IllegalArgumentException(message);
            }
        }

        private static void requirePositiveOrZero(Duration value, String name) {
            if (value == null || value.isNegative()) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
        }
    }
}
