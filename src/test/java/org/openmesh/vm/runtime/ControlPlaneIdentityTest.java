package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

class ControlPlaneIdentityTest {

    @Test
    void anUnknownHelloIsRejectedAndTheSocketClosed() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            try (Socket socket = new Socket("127.0.0.1", node.port())) {
                socket.setSoTimeout(2_000);
                DataInputStream in = new DataInputStream(
                        new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(
                        new BufferedOutputStream(socket.getOutputStream()));
                byte[] hello = Codec.encode(new WireMessage.Hello("evil"));
                out.writeInt(hello.length);
                out.write(hello);
                out.flush();

                readFrame(in); // server HELLO
                assertThrows(EOFException.class, () -> readFrame(in));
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
