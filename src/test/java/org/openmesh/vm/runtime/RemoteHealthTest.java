package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestFrames;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class RemoteHealthTest {

    @Test
    void aNodeReadsAnotherNodesHealth() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                     .peer("b", "127.0.0.1", portB).build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build()) {
            a.start();
            b.start();
            TestSupport.awaitContact(a, "b");
            b.createActor("counter-1", CounterActor.TYPE, false);

            NodeHealth remote = a.remoteHealth("b", Duration.ofSeconds(5)).orElseThrow();
            assertEquals("b", remote.nodeId());
            assertTrue(remote.started());
            assertEquals(1, remote.localActors());

            Map<String, NodeHealth> cluster = a.clusterHealth(Duration.ofSeconds(5));
            assertEquals(Set.of("a", "b"), cluster.keySet());
            assertEquals(1, cluster.get("b").localActors());
        }
    }

    @Test
    void anUnknownNodeIsEmpty() {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0).build()) {
            a.start();
            assertTrue(a.remoteHealth("nope", Duration.ofSeconds(1)).isEmpty());
        }
    }

    @Test
    void aSilentPeerTimesOutAndReleasesItsPermit() throws Exception {
        int probePort = TestSupport.freePort();
        try (SilentPeer probe = new SilentPeer(probePort);
             OpenMeshNode a = TestSupport.counterNode("a", 0)
                     .failureTimeout(Duration.ofSeconds(5))
                     .peer("probe", "127.0.0.1", probePort).build()) {
            a.start();
            TestSupport.awaitContact(a, "probe");
            assertThrows(HealthTimeoutException.class,
                    () -> a.remoteHealth("probe", Duration.ofMillis(200)));
            // A second call must time out again, not fail fast on a leaked permit.
            assertThrows(HealthTimeoutException.class,
                    () -> a.remoteHealth("probe", Duration.ofMillis(200)));
        }
    }

    @Test
    void clusterHealthOmitsAnUnreachablePeer() throws Exception {
        int probePort = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", probePort).build()) {
            a.start();
            try (TestPeer probe = TestPeer.connect("probe", a.port())) {
                probe.send(new WireMessage.Heartbeat("probe", 1L));
                TestSupport.awaitContact(a, "probe");

                Map<String, NodeHealth> cluster = a.clusterHealth(Duration.ofMillis(300));

                assertEquals(Set.of("a"), cluster.keySet());
                assertEquals("a", cluster.get("a").nodeId());
            }
        }
    }

    @Test
    void aSixtyFifthPendingProbeFailsFast() throws Exception {
        int probePort = TestSupport.freePort();
        try (SilentPeer probe = new SilentPeer(probePort);
             OpenMeshNode a = TestSupport.counterNode("a", 0)
                     .failureTimeout(Duration.ofSeconds(5))
                     .peer("probe", "127.0.0.1", probePort).build()) {
            a.start();
            TestSupport.awaitContact(a, "probe");

            List<Thread> callers = new ArrayList<>(64);
            for (int i = 0; i < 64; i++) {
                callers.add(Thread.ofVirtual().start(() -> {
                    try {
                        a.remoteHealth("probe", Duration.ofSeconds(2));
                    } catch (RuntimeException expected) {
                        // The probe is silent; only the permit count matters here.
                    }
                }));
            }
            TestSupport.await(Duration.ofSeconds(5),
                    () -> a.pendingHealthRequestCount() == 64, "64 pending health probes");

            IllegalStateException exhausted = assertThrows(IllegalStateException.class,
                    () -> a.remoteHealth("probe", Duration.ofSeconds(2)));
            assertTrue(exhausted.getMessage().contains("too many pending health requests"),
                    exhausted.getMessage());

            for (Thread caller : callers) {
                caller.interrupt();
            }
            for (Thread caller : callers) {
                caller.join(Duration.ofSeconds(5));
            }
        }
    }

    @Test
    void clusterHealthOmitsTwoSilentPeersAndKeepsTheHealthyOne() throws Exception {
        int silent1Port = TestSupport.freePort();
        int silent2Port = TestSupport.freePort();
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (SilentPeer silent1 = new SilentPeer("silent1", silent1Port);
             SilentPeer silent2 = new SilentPeer("silent2", silent2Port);
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build();
             OpenMeshNode a = TestSupport.counterNode("a", portA)
                     .peer("silent1", "127.0.0.1", silent1Port)
                     .peer("silent2", "127.0.0.1", silent2Port)
                     .peer("b", "127.0.0.1", portB).build()) {
            a.start();
            b.start();
            TestSupport.awaitContact(a, "silent1");
            TestSupport.awaitContact(a, "silent2");
            TestSupport.awaitContact(a, "b");
            b.createActor("counter-1", CounterActor.TYPE, false);

            Map<String, NodeHealth> cluster = a.clusterHealth(Duration.ofSeconds(2));

            assertEquals(Set.of("a", "b"), cluster.keySet());
            assertEquals(1, cluster.get("b").localActors());
        }
    }

    @Test
    void clusterHealthKeepsAnAnsweredPeerWhenTheSilentPeerExhaustsTheDeadline() throws Exception {
        int probePort = TestSupport.freePort();
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (SilentPeer probe = new SilentPeer(probePort);
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build();
             OpenMeshNode a = TestSupport.counterNode("a", portA)
                     .peer("probe", "127.0.0.1", probePort)
                     .peer("b", "127.0.0.1", portB).build()) {
            a.start();
            b.start();
            TestSupport.awaitContact(a, "probe");
            TestSupport.awaitContact(a, "b");
            b.createActor("counter-1", CounterActor.TYPE, false);

            Map<String, NodeHealth> cluster = a.clusterHealth(Duration.ofSeconds(2));

            assertEquals(Set.of("a", "b"), cluster.keySet());
            assertEquals(1, cluster.get("b").localActors());
        }
    }

    @Test
    void aSnapshotNamingAnotherNodeIsRejected() throws Exception {
        int probePort = TestSupport.freePort();
        try (MismatchedHealthPeer probe = new MismatchedHealthPeer(probePort);
             OpenMeshNode a = TestSupport.counterNode("a", 0)
                     .peer("probe", "127.0.0.1", probePort).build()) {
            a.start();
            TestSupport.awaitContact(a, "probe");

            assertTrue(a.remoteHealth("probe", Duration.ofSeconds(2)).isEmpty());
        }
    }
}

/** A listening peer that completes the handshake, stays alive, and answers no frames. */
final class SilentPeer implements AutoCloseable {

    private final ServerSocket server;
    private final String nodeId;
    private final AtomicBoolean running = new AtomicBoolean(true);

    SilentPeer(int port) throws IOException {
        this("probe", port);
    }

    SilentPeer(String nodeId, int port) throws IOException {
        this.nodeId = nodeId;
        server = new ServerSocket(port, 1, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().start(() -> {
            try (Socket socket = server.accept();
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
                TestFrames.writeFrame(out, new WireMessage.Hello(nodeId));
                TestFrames.readFrame(in);                       // the node's HELLO
                Thread.ofPlatform().daemon().start(() -> {      // stay alive, answer nothing
                    while (running.get()) {
                        try {
                            TestFrames.writeFrame(out, new WireMessage.Heartbeat(nodeId, 1L));
                            Thread.sleep(100);
                        } catch (Exception stop) {
                            return;
                        }
                    }
                });
                while (in.read() != -1) {                       // health requests are ignored
                }
            } catch (IOException ignored) {
            }
        });
    }

    @Override
    public void close() throws IOException {
        running.set(false);
        server.close();
    }
}

/**
 * A peer that answers a health probe with a matching envelope but a snapshot that names another
 * node, so only the inner snapshot check can reject it.
 */
final class MismatchedHealthPeer implements AutoCloseable {

    private final ServerSocket server;

    MismatchedHealthPeer(int port) throws IOException {
        server = new ServerSocket(port, 1, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().start(() -> {
            try (Socket socket = server.accept();
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
                TestFrames.writeFrame(out, new WireMessage.Hello("probe"));
                TestFrames.readFrame(in);                       // the node's HELLO
                TestFrames.writeFrame(out, new WireMessage.Heartbeat("probe", 1L));
                boolean answered = false;
                while (true) {
                    WireMessage message = TestFrames.readFrame(in);
                    if (message instanceof WireMessage.HealthRequest request && !answered) {
                        answered = true;
                        TestFrames.writeFrame(out, new WireMessage.HealthReply(
                                request.requestId(), true, "probe", "", healthFor("other")));
                    }
                }
            } catch (IOException ignored) {
            }
        });
    }

    private static WireMessage.WireHealth healthFor(String nodeId) {
        return new WireMessage.WireHealth(nodeId, true, false,
                0, 0, 0, 0, 0, 0, List.of(), 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, null);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
