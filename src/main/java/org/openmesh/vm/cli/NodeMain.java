package org.openmesh.vm.cli;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.runtime.NodeHealth;
import org.openmesh.vm.runtime.OpenMeshNode;
import org.openmesh.vm.runtime.StateSnapshot;

/**
 * Tiny line-oriented node for demos and the process-level failover test.
 *
 * <p>Commands are read from stdin, one per line. Responses are ASCII lines on stdout. This is
 * not an admin protocol; a real control plane will replace it.</p>
 */
public final class NodeMain {

    private NodeMain() {
    }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        configureLogging(options.logLevel);
        OpenMeshNode.Builder builder = OpenMeshNode.builder(options.nodeId, options.port)
                .bindAddress(options.bindHost)
                .actorType(CounterActor.TYPE, CounterActor::new)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(options.failureTimeoutMs))
                .replicationInterval(Duration.ofMillis(20))
                .callTimeout(Duration.ofMillis(options.callTimeoutMs));
        for (Peer peer : options.peers) {
            builder.peer(peer.id, peer.host, peer.port);
        }
        OpenMeshNode node = builder.build();
        node.start();
        System.out.println("READY " + node.nodeId() + " " + node.port());
        System.out.flush();

        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            node.close();
            stopped.countDown();
        }, "openmesh-shutdown"));
        boolean stoppedByCommand = false;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!handle(node, line.trim())) {
                    stoppedByCommand = true;
                    break;
                }
            }
            // A service manager often starts the node with stdin at /dev/null. Do not treat EOF
            // as STOP; keep serving until the process is signalled or STOP is read.
            if (!stoppedByCommand) {
                stopped.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            node.close();
            stopped.countDown();
        }
    }

    private static boolean handle(OpenMeshNode node, String line) {
        if (line.isEmpty()) {
            return true;
        }
        String[] parts = line.split("\\s+");
        try {
            switch (parts[0].toUpperCase(java.util.Locale.ROOT)) {
                case "CREATE" -> {
                    if (parts.length < 2) {
                        throw new IllegalArgumentException(
                                "usage: CREATE <actorId> [durable|volatile]");
                    }
                    ActorId actor = ActorId.of(parts[1]);
                    String mode = parts.length > 2
                            ? parts[2].toLowerCase(java.util.Locale.ROOT) : "durable";
                    if (!mode.equals("durable") && !mode.equals("volatile")) {
                        throw new IllegalArgumentException(
                                "mode must be durable or volatile");
                    }
                    node.createActor(actor, CounterActor.TYPE);
                    reply("OK " + actor + " replicated");
                }
                case "TELL" -> {
                    ActorId actor = ActorId.of(parts[1]);
                    node.tell(actor, CounterActor.delta(Long.parseLong(parts[2])));
                    reply("OK tell " + actor);
                }
                case "STATE" -> {
                    ActorId actor = ActorId.of(parts[1]);
                    StateSnapshot snapshot = node.queryState(actor);
                    reply("STATE " + actor + " " + CounterActor.value(snapshot.state()) + " "
                            + snapshot.ownerNode() + " " + snapshot.version());
                }
                case "MOVE" -> {
                    node.move(ActorId.of(parts[1]), parts[2]);
                    reply("OK move " + parts[1] + " " + parts[2]);
                }
                case "FLUSH" -> {
                    long version = node.flush(ActorId.of(parts[1]));
                    reply("FLUSH " + version);
                }
                case "WHERE" -> {
                    ActorId actor = ActorId.of(parts[1]);
                    String where = node.placement(actor)
                            .map(placement -> placement.nodeId() + " " + placement.epoch())
                            .orElse("none 0");
                    reply("WHERE " + actor + " " + where);
                }
                case "STATUS" -> reply(formatHealth(node.health()));
                case "WAIT" -> {
                    String peer = parts[1];
                    long deadline = System.nanoTime() + 60_000_000_000L;
                    while (!node.isAlive(peer) && System.nanoTime() < deadline) {
                        Thread.sleep(20);
                    }
                    if (!node.isAlive(peer)) {
                        throw new IllegalStateException("peer did not contact us: " + peer);
                    }
                    reply("OK wait " + peer);
                }
                case "SLEEP" -> Thread.sleep(Long.parseLong(parts[1]));
                case "STOP", "QUIT" -> {
                    return false;
                }
                default -> reply("ERR unknown command: " + parts[0]);
            }
        } catch (RuntimeException | InterruptedException e) {
            reply("ERR " + e.getClass().getSimpleName() + ": "
                    + String.valueOf(e.getMessage()).replace('\n', ' '));
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static void configureLogging(String levelName) {
        Level level = toLevel(levelName);
        Logger root = Logger.getLogger("");
        root.setLevel(level);
        for (Handler handler : root.getHandlers()) {
            handler.setLevel(level);
        }
    }

    private static Level toLevel(String name) {
        return switch (name.toUpperCase()) {
            case "DEBUG", "TRACE" -> Level.FINE;
            case "INFO" -> Level.INFO;
            case "WARN", "WARNING" -> Level.WARNING;
            case "ERROR" -> Level.SEVERE;
            default -> Level.parse(name.toUpperCase());
        };
    }

    private static void reply(String line) {
        System.out.println(line);
        System.out.flush();
    }

    private static String formatHealth(NodeHealth health) {
        return "STATUS node=" + health.nodeId() + " started=" + health.started()
                + " actors=" + health.localActors() + " replicas=" + health.heldReplicas()
                + " peers=" + health.peers() + " alive=" + health.alivePeers()
                + " dead=" + health.deadPeers() + " deadIds=" + health.deadPeerIds()
                + " deadAgeMs=" + health.oldestDeadPeerAgeMillis()
                + " tells=" + health.pendingTells() + " tellAgeMs="
                + health.oldestPendingTellAgeMillis() + " pushes=" + health.pendingPushes()
                + " moves=" + health.pendingMoves() + " directory=" + health.directoryEntries()
                + " flushes=" + health.pendingFlushes() + " flushAgeMs="
                + health.oldestPendingFlushAgeMillis() + " unsynced="
                + health.unsyncedMailboxes() + " lag=" + health.replicationLagActors()
                + " unreplicated=" + health.unreplicatedDurableActors()
                + " mailboxDepth=" + health.mailboxDepth() + " outbound="
                + health.outboundQueueDepth() + " dropped=" + health.droppedFrames()
                + " droppedInbound=" + health.droppedInbound()
                + " droppedControl=" + health.droppedControl()
                + " droppedMailbox=" + health.droppedMailbox()
                + " droppedTells=" + health.droppedPendingTells()
                + " droppedUnknown=" + health.droppedUnknownActor()
                + " blocks=" + health.allocatedBlocks() + " slabs=" + health.slabCount();
    }

    private record Peer(String id, String host, int port) {
    }

    private record Options(String nodeId, String bindHost, int port, int failureTimeoutMs,
                           int callTimeoutMs, java.util.List<Peer> peers, String logLevel) {

        private static Options parse(String[] args) {
            String id = null;
            String bindHost = "127.0.0.1";
            int port = -1;
            int failureTimeout = 1500;
            int callTimeout = 5000;
            String logLevel = "INFO";
            java.util.List<Peer> peers = new java.util.ArrayList<>();
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--id" -> id = args[++i];
                    case "--bind" -> bindHost = args[++i];
                    case "--port" -> port = Integer.parseInt(args[++i]);
                    case "--failure-timeout-ms" -> failureTimeout = Integer.parseInt(args[++i]);
                    case "--call-timeout-ms" -> callTimeout = Integer.parseInt(args[++i]);
                    case "--log-level" -> logLevel = args[++i];
                    case "--peers" -> {
                        for (String entry : args[++i].split(",")) {
                            if (entry.isBlank()) {
                                continue;
                            }
                            int at = entry.indexOf('@');
                            int colon = entry.lastIndexOf(':');
                            if (at <= 0 || colon <= at) {
                                throw new IllegalArgumentException("bad peer: " + entry);
                            }
                            peers.add(new Peer(entry.substring(0, at), entry.substring(at + 1, colon),
                                    Integer.parseInt(entry.substring(colon + 1))));
                        }
                    }
                    default -> throw new IllegalArgumentException("unknown argument: " + arg);
                }
            }
            if (id == null || port < 0) {
                throw new IllegalArgumentException(
                        "usage: NodeMain --id <node> --port <port>"
                                + " [--peers a@host:port,...] [--log-level INFO|DEBUG]");
            }
            toLevel(logLevel);
            return new Options(id, bindHost, port, failureTimeout, callTimeout, peers, logLevel);
        }
    }
}
