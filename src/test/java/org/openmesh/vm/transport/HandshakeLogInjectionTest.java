package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/**
 * A rejected handshake identity is attacker-controlled: it may contain newlines or megabytes of
 * text. It must never reach the log unbounded or unserialized.
 */
class HandshakeLogInjectionTest {

    @Test
    void rejectedHandshakeIdentitiesAreBoundedAndSingleLine() throws Exception {
        Logger logger = Logger.getLogger(TcpTransport.class.getName());
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (TcpTransport transport = new TcpTransport("a", 0)) {
            transport.addPeer("b", "127.0.0.1", TestSupport.freePort());
            transport.start();

            sendHandshake(transport.port(), "evil\nSEVERE injected line");
            sendHandshake(transport.port(), "x".repeat(1_000_000));
            sendHandshake(transport.port(), "evil\u0085SEVERE forged\u2028line\u2029end");

            assertTrue(!records.isEmpty(), "a rejected handshake should be logged");
            for (LogRecord record : records) {
                String message = record.getMessage();
                assertTrue(message != null && !message.contains("\n") && !message.contains("\r")
                                && !message.contains("\u0085") && !message.contains("\u2028")
                                && !message.contains("\u2029"),
                        "log records must stay on one line: " + describe(message));
                assertTrue(message == null || message.length() < 512,
                        "log records must be bounded, was " + (message == null ? 0
                                : message.length()) + " chars");
                assertTrue(message == null || !message.contains("SEVERE injected"),
                        "attacker text must not be logged verbatim: " + describe(message));
            }
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }

    private static String describe(String message) {
        return message == null ? "<null>" : message.substring(0, Math.min(80, message.length()));
    }

    private static void sendHandshake(int port, String nodeId) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(2_000);
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in); // the server sends its HELLO first
            byte[] payload = Codec.encode(new WireMessage.Hello(nodeId));
            try {
                out.writeInt(payload.length);
                out.write(payload);
                out.flush();
            } catch (IOException peerClosed) {
                // An oversized handshake frame is rejected from its length prefix, so the
                // server may reset the connection while the payload is still being written.
                return;
            }
            // The server rejects the identity and closes the connection.
            try {
                while (in.read() >= 0) {
                    // drain
                }
            } catch (IOException expected) {
                // closed
            }
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
