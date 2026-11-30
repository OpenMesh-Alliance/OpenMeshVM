package org.openmesh.vm;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/** Raw protocol client used by tests that need to send malformed or hostile frames. */
public final class TestPeer implements AutoCloseable {

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;

    private TestPeer(Socket socket, DataInputStream in, DataOutputStream out) {
        this.socket = socket;
        this.in = in;
        this.out = out;
    }

    public static TestPeer connect(String nodeId, int port) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), 2_000);
        socket.setSoTimeout(5_000);
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        write(out, Codec.encode(new WireMessage.Hello(nodeId)));
        readFrame(in); // server HELLO
        return new TestPeer(socket, in, out);
    }

    public void send(WireMessage message) throws IOException {
        write(out, Codec.encode(message));
    }

    /** Sends an arbitrary payload, bypassing the codec (for protocol fuzz tests). */
    public void sendRaw(byte[] payload) throws IOException {
        write(out, payload);
    }

    /** Reads the next frame from the server (for negative/ack assertions). */
    public WireMessage receive() throws IOException {
        return readFrame(in);
    }

    public void readTimeoutMillis(int millis) throws IOException {
        socket.setSoTimeout(millis);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    private static void write(DataOutputStream out, byte[] payload) throws IOException {
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length <= 0 || length > Codec.MAX_BYTES) {
            throw new IOException("invalid frame length " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
