package org.openmesh.vm.socket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One accepted socket.
 *
 * <p>Retainable and thread-safe: the application may store it and close it from any thread. The
 * close reason is first-writer-wins, so a foreign {@link #close()} and a handler failure cannot
 * both claim the same connection.</p>
 */
public final class Connection {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final InetSocketAddress remote;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<CloseReason> reason = new AtomicReference<>();
    private final AtomicReference<Throwable> cause = new AtomicReference<>();

    Connection(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
        if (!(socket.getRemoteSocketAddress() instanceof InetSocketAddress peer)) {
            throw new IOException("unsupported peer address family: " + socket.getRemoteSocketAddress());
        }
        this.remote = peer;
    }

    public InputStream in() {
        return in;
    }

    public OutputStream out() {
        return out;
    }

    public Socket socket() {
        return socket;
    }

    public InetSocketAddress remote() {
        return remote;
    }

    public boolean isOpen() {
        return !closed.get();
    }

    /** Closes the socket. Idempotent, legal from any thread. */
    public void close() {
        closeAs(CloseReason.CLOSED_BY_APP, null);
    }

    /** Records the first reason and closes the socket. Idempotent. */
    void closeAs(CloseReason closeReason, Throwable error) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        reason.compareAndSet(null, closeReason);
        if (error != null) {
            cause.compareAndSet(null, error);
        }
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    /**
     * Records a reason without closing, so the library can close after the reason is decided.
     *
     * @return true when this call set the reason
     */
    boolean markReason(CloseReason closeReason, Throwable error) {
        if (reason.compareAndSet(null, closeReason)) {
            if (error != null) {
                cause.set(error);
            }
            return true;
        }
        return false;
    }

    CloseReason reason() {
        return reason.get();
    }

    Throwable cause() {
        return cause.get();
    }
}
