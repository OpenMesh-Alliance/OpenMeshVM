package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;

class ProtocolVersionTest {

    @Test
    void pinsTheWireProtocolVersion() {
        assertEquals(3, Codec.PROTOCOL_VERSION);
    }

    @Test
    void rejectsAPeerWithADifferentProtocolVersion() throws Exception {
        int port = TestSupport.freePort();
        try (OpenMeshNode node = OpenMeshNode.builder("a", port)
                .peer("c", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            try (Socket socket = new Socket("127.0.0.1", node.port())) {
                socket.setSoTimeout(3_000);
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                byte[] payload = Codec.encode(new WireMessage.Hello("c", 1));
                out.writeInt(payload.length);
                out.write(payload);
                out.flush();

                InputStream in = socket.getInputStream();
                byte[] buffer = new byte[256];
                int received = 0;
                try {
                    while (true) {
                        int read = in.read(buffer);
                        if (read < 0) {
                            break;
                        }
                        received += read;
                    }
                } catch (SocketTimeoutException e) {
                    fail("node did not close the version-mismatched session");
                }
                assertTrue(received > 0, "node should send its own HELLO before closing");
            }
        }
    }
}
