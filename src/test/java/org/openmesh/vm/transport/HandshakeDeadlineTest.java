package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class HandshakeDeadlineTest {

    @Test
    void aDribblingPeerHitsTheTotalDeadline() throws Exception {
        PipedOutputStream writerSide = new PipedOutputStream();
        DataInputStream in = new DataInputStream(new PipedInputStream(writerSide));
        Thread writer = new Thread(() -> {
            try {
                writerSide.write(new byte[] {0, 0, 0, 20});
                writerSide.flush();
                for (int i = 0; i < 20; i++) {
                    writerSide.write('x');
                    writerSide.flush();
                    Thread.sleep(50);
                }
            } catch (Exception ignored) {
                // the reader gives up first
            }
        }, "dribbling-writer");
        writer.setDaemon(true);

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
        long startedAt = System.nanoTime();
        writer.start();
        assertThrows(SocketTimeoutException.class,
                () -> TcpTransport.readFrame(in, () -> {
                }, 4_096, deadline),
                "the total handshake budget must cut a slow sender");
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        assertTrue(elapsedMillis < 2_000, "cut within the budget, took " + elapsedMillis + " ms");
        writer.interrupt();
    }
}
