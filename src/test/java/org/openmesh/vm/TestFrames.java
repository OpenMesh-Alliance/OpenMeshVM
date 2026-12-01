package org.openmesh.vm;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * Frame I/O for tests that drive a raw socket. One guarded implementation keeps every copy in
 * sync with the production length bound and with the single-writer synchronization rule.
 */
public final class TestFrames {

    private TestFrames() {
    }

    /** Reads one length-prefixed frame, rejecting a corrupt length before allocating. */
    public static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length <= 0 || length > Codec.MAX_BYTES) {
            throw new IOException("invalid frame length: " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }

    /** Writes one frame; synchronized so a background heartbeat writer cannot interleave. */
    public static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
        byte[] payload = Codec.encode(message);
        synchronized (out) {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }
    }
}
