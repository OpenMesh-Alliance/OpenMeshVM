package org.openmesh.vm.socket;

import java.net.Socket;

/**
 * Waits for a connection slot off the acceptor thread.
 *
 * <p>A throttled socket must not stall the accept loop: one short-lived thread per throttled
 * socket waits here, while the acceptor is already back in {@code accept()}.</p>
 */
final class Admission implements Runnable {

    private final SocketServer server;
    private final Socket socket;
    private final long retryWaitMillis;
    private final int retryCount;

    Admission(SocketServer server, Socket socket, long retryWaitMillis, int retryCount) {
        this.server = server;
        this.socket = socket;
        this.retryWaitMillis = retryWaitMillis;
        this.retryCount = retryCount;
    }

    @Override
    public void run() {
        try {
            long waitedMillis = 0;
            for (int attempt = 0; attempt <= retryCount; attempt++) {
                if (server.tryReserve(socket)) {
                    try {
                        server.startConnection(socket);
                    } catch (RuntimeException | Error failure) {
                        server.releaseReservation(socket);
                        throw failure;
                    }
                    return;
                }
                if (attempt == retryCount) {
                    break;
                }
                if (retryWaitMillis > 0) {
                    try {
                        Thread.sleep(retryWaitMillis);
                    } catch (InterruptedException e) {
                        // stop() interrupted the wait: abandon the socket without a rejection event
                        server.abandonAdmission(socket);
                        return;
                    }
                    waitedMillis += retryWaitMillis;
                }
            }
            server.rejectOverLimit(socket, waitedMillis);
        } finally {
            server.admissionFinished();
        }
    }
}
