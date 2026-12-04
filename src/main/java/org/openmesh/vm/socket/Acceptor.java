package org.openmesh.vm.socket;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * One accept loop. Own threads call {@link SocketServer#acceptListener()}; accepted sockets are
 * handed off and this loop returns to waiting immediately.
 */
final class Acceptor implements Runnable {

    private final SocketServer server;
    private final Transport transport;
    private final ServerSocket listener;
    private final long backoffMillis;
    private volatile boolean running = true;

    Acceptor(SocketServer server, Transport transport, ServerSocket listener, long backoffMillis) {
        this.server = server;
        this.transport = transport;
        this.listener = listener;
        this.backoffMillis = backoffMillis;
    }

    void stop() {
        running = false;
    }

    @Override
    public void run() {
        while (running) {
            Socket accepted;
            try {
                accepted = transport.accept(listener);
            } catch (IOException e) {
                if (!running || listener.isClosed()) {
                    return;
                }
                server.acceptFailed(e);
                pause(backoffMillis);
                continue;
            }
            try {
                server.handleAccepted(accepted);
            } catch (RuntimeException | Error failure) {
                // A refused handoff must cost one socket, not the whole accept loop.
                closeQuietly(accepted);
                server.acceptFailed(new IOException("connection handoff failed", failure));
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    private static final long MIN_ACCEPT_PAUSE_MS = 10;

    private static void pause(long millis) {
        try {
            // A persistent accept failure (EMFILE/ENFILE) must never become a hot loop, even when
            // the caller configures a zero backoff.
            Thread.sleep(Math.max(MIN_ACCEPT_PAUSE_MS, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
