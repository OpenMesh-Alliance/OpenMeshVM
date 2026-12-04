package org.openmesh.vm;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.runtime.OpenMeshNode;
import org.openmesh.vm.runtime.StateSnapshot;

/** Shared helpers for tests. Integration tests may sleep; unit tests may not. */
public final class TestSupport {

    public static final Duration WAIT = Duration.ofSeconds(20);

    private TestSupport() {
    }

    private static final java.util.Set<Integer> RESERVED_PORTS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static int freePort() {
        while (true) {
            try (ServerSocket socket = new ServerSocket(0)) {
                int port = socket.getLocalPort();
                if (RESERVED_PORTS.add(port)) {
                    return port;
                }
            } catch (IOException e) {
                throw new IllegalStateException("cannot allocate a free port", e);
            }
        }
    }

    public static OpenMeshNode.Builder counterNode(String nodeId, int port) {
        return OpenMeshNode.builder(nodeId, port)
                .actorType(CounterActor.TYPE, CounterActor::new)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(800))
                .replicationInterval(Duration.ofMillis(20))
                .callTimeout(Duration.ofSeconds(10));
    }

    public static void awaitContact(OpenMeshNode node, String peer) {
        await(WAIT, () -> node.isAlive(peer),
                "peer " + peer + " to contact " + node.nodeId());
    }

    public static void awaitValue(OpenMeshNode node, ActorId actor, long expected) {
        awaitValue(node, actor, expected, WAIT);
    }

    public static void awaitValue(OpenMeshNode node, ActorId actor, long expected, Duration wait) {
        await(wait, () -> {
            try {
                return CounterActor.value(node.queryState(actor).state()) == expected;
            } catch (RuntimeException e) {
                return false;
            }
        }, "actor " + actor + " to reach " + expected);
    }

    public static long value(OpenMeshNode node, ActorId actor) {
        StateSnapshot snapshot = node.queryState(actor);
        return CounterActor.value(snapshot.state());
    }

    public static void await(Duration timeout, BooleanSupplier condition, String description) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for " + description, e);
            }
        }
        throw new AssertionError("timed out waiting for " + description);
    }
}
