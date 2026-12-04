package org.openmesh.vm.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.runtime.NodeHealth;
import org.openmesh.vm.runtime.NodeLogging;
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
        Options options;
        OpenMeshNode node;
        try {
            options = Options.parse(args);
            configureLogging(options.logLevel);
            OpenMeshNode.Builder builder = OpenMeshNode.builder(options.nodeId, options.port)
                    .actorType(CounterActor.TYPE, CounterActor::new)
                    .heartbeatInterval(Duration.ofMillis(100))
                    .failureTimeout(Duration.ofMillis(options.failureTimeoutMs))
                    .replicationInterval(Duration.ofMillis(20))
                    .callTimeout(Duration.ofMillis(options.callTimeoutMs));
            for (Peer peer : options.peers) {
                builder.peer(peer.id, peer.host, peer.port);
            }
            node = builder.build();
            node.start();
        } catch (RuntimeException invalid) {
            // A typo in a service unit (or a port still held by the old process) should not
            // surface as a Java stack trace.
            String message = invalid.getMessage() == null
                    ? invalid.getClass().getSimpleName() : invalid.getMessage();
            System.err.println("ERR " + message);
            System.err.println("usage: NodeMain --id <node> --port <port>"
                    + " [--peers a@host:port,...] [--log-level INFO|DEBUG|WARN|ERROR]");
            System.exit(2);
            return;
        }

        System.getLogger(NodeMain.class.getName()).log(System.Logger.Level.INFO,
                "OpenMeshVM " + buildVersion() + " starting as node " + options.nodeId
                        + " on port " + node.port());

        CountDownLatch stopped = new CountDownLatch(1);
        Runnable close = () -> {
            node.close();
            stopped.countDown();
        };
        Thread shutdownHook = new Thread(close, "openmesh-" + options.nodeId + "-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        System.out.println("READY " + node.nodeId() + " " + node.port()
                + " build=" + buildVersion());
        System.out.flush();

        Thread.ofVirtual().name("openmesh-stdin").start(() -> readCommands(node, close));
        stopped.await();
        close.run();
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // The JVM is already shutting down through the hook.
        }
    }

    /**
     * Build identity from the jar manifest. {@code dev} when running from classes; CI replaces
     * the default {@code Implementation-Build: dev} with the commit SHA so two builds of
     * different commits can be told apart during a deploy or rollback.
     */
    static String buildVersion() {
        String version = NodeMain.class.getPackage().getImplementationVersion();
        if (version == null || version.isBlank()) {
            return "dev";
        }
        String build = buildStamp();
        return build == null || build.isBlank() || build.equals("dev")
                ? version : version + "+" + build;
    }

    private static String buildStamp() {
        try {
            java.util.jar.Manifest manifest = new java.util.jar.Manifest(
                    NodeMain.class.getResourceAsStream("/META-INF/MANIFEST.MF"));
            String build = manifest.getMainAttributes().getValue("Implementation-Build");
            return build == null ? null : build.trim();
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Reads commands from stdin until {@code STOP}/{@code QUIT}. EOF only ends the reader: a
     * service manager usually provides {@code /dev/null} or no stdin at all, and the node must
     * keep serving until a signal or an explicit stop command.
     */
    private static void readCommands(OpenMeshNode node, Runnable close) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!handle(node, line.trim())) {
                    close.run();
                    return;
                }
            }
        } catch (IOException e) {
            System.getLogger(NodeMain.class.getName()).log(System.Logger.Level.WARNING,
                    "[" + node.nodeId() + "] stdin unavailable; the node keeps serving: "
                            + e.getMessage());
        }
    }

    static boolean handle(OpenMeshNode node, String line) {
        if (line.isEmpty()) {
            return true;
        }
        String[] parts = line.split("\\s+");
        try {
            switch (parts[0].toUpperCase()) {
                case "CREATE" -> {
                    if (parts.length < 3 || parts.length > 4) {
                        throw new IllegalArgumentException(
                                "usage: CREATE <actor> durable|volatile [capacity]");
                    }
                    ActorId actor = ActorId.of(parts[1]);
                    String mode = parts[2].toLowerCase();
                    if (!mode.equals("durable") && !mode.equals("volatile")) {
                        throw new IllegalArgumentException("mode must be durable or volatile");
                    }
                    boolean durable = mode.equals("durable");
                    if (parts.length == 4) {
                        int capacity;
                        try {
                            capacity = Integer.parseInt(parts[3]);
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException(
                                    "usage: CREATE <actor> durable|volatile [capacity]");
                        }
                        node.createActor(actor, CounterActor.TYPE, durable, capacity);
                        reply("OK " + actor + " " + mode + " " + capacity);
                    } else {
                        node.createActor(actor, CounterActor.TYPE, durable);
                        reply("OK " + actor + " " + mode);
                    }
                }
                case "TELL" -> {
                    expect(parts, 3, "TELL <actor> <delta>");
                    ActorId actor = ActorId.of(parts[1]);
                    node.tell(actor, CounterActor.delta(Long.parseLong(parts[2])));
                    reply("OK tell " + actor);
                }
                case "ASK" -> {
                    expect(parts, 2, "ASK <actor>");
                    ActorId actor = ActorId.of(parts[1]);
                    byte[] answer = node.ask(actor, new byte[0], Duration.ofSeconds(5));
                    reply("ASK " + CounterActor.value(answer));
                }
                case "DELETE" -> {
                    expect(parts, 2, "DELETE <actor>");
                    boolean removed = node.deleteActor(ActorId.of(parts[1]),
                            Duration.ofSeconds(5));
                    reply("DELETE " + (removed ? "ok" : "absent"));
                }
                case "STATE" -> {
                    expect(parts, 2, "STATE <actor>");
                    ActorId actor = ActorId.of(parts[1]);
                    StateSnapshot snapshot = node.queryState(actor);
                    reply("STATE " + actor + " " + CounterActor.value(snapshot.state()) + " "
                            + snapshot.ownerNode() + " " + snapshot.version());
                }
                case "MOVE" -> {
                    expect(parts, 3, "MOVE <actor> <node>");
                    node.move(ActorId.of(parts[1]), parts[2]);
                    reply("OK move " + parts[1] + " " + parts[2]);
                }
                case "FLUSH" -> {
                    expect(parts, 2, "FLUSH <actor>");
                    long version = node.flush(ActorId.of(parts[1]));
                    reply("FLUSH " + version);
                }
                case "WHERE" -> {
                    expect(parts, 2, "WHERE <actor>");
                    ActorId actor = ActorId.of(parts[1]);
                    String where = node.placement(actor)
                            .map(placement -> placement.nodeId() + " " + placement.epoch())
                            .orElse("none 0");
                    reply("WHERE " + actor + " " + where);
                }
                case "STATUS" -> {
                    expect(parts, 1, "STATUS");
                    reply(formatHealth(node.health()));
                }
                case "WAIT" -> {
                    expect(parts, 2, "WAIT <peer>");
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
                case "SLEEP" -> {
                    expect(parts, 2, "SLEEP <millis>");
                    Thread.sleep(Long.parseLong(parts[1]));
                }
                case "STOP", "QUIT" -> {
                    expect(parts, 1, parts[0]);
                    return false;
                }
                default -> reply("ERR unknown command: " + parts[0]);
            }
        } catch (RuntimeException | InterruptedException e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage().replace('\n', ' ');
            reply("ERR " + message);
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static void expect(String[] parts, int expected, String usage) {
        if (parts.length != expected) {
            throw new IllegalArgumentException("usage: " + usage);
        }
    }

    private static void configureLogging(String levelName) {
        NodeLogging.install(levelName);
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
                + health.outboundQueueDepth() + " outboundBytes=" + health.outboundQueuedBytes()
                + " dropped=" + health.droppedFrames() + " inboundDropped="
                + health.inboundDroppedFrames() + " inboundRejected=" + health.inboundRejections()
                + " acceptFailures=" + health.acceptFailures() + " repairs=" + health.pendingRepairs()
                + " repairAgeMs=" + health.oldestPendingRepairAgeMillis()
                + " blocks=" + health.allocatedBlocks() + " slabs=" + health.slabCount()
                + " store=" + formatStore(health);
    }

    private static String formatStore(NodeHealth health) {
        org.openmesh.vm.store.StoreStats store = health.store();
        if (store == null) {
            return "off";
        }
        return "keys=" + store.keys() + " bytes=" + store.bytes()
                + " replicas=" + store.replicas();
    }

    private record Peer(String id, String host, int port) {
    }

    private record Options(String nodeId, int port, int failureTimeoutMs, int callTimeoutMs,
                           java.util.List<Peer> peers, String logLevel) {

        private static Options parse(String[] args) {
            String id = null;
            int port = -1;
            int failureTimeout = 1500;
            int callTimeout = 5000;
            String logLevel = "INFO";
            java.util.List<Peer> peers = new java.util.ArrayList<>();
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--id" -> id = value(args, ++i, arg);
                    case "--port" -> port = Integer.parseInt(value(args, ++i, arg));
                    case "--failure-timeout-ms" ->
                            failureTimeout = Integer.parseInt(value(args, ++i, arg));
                    case "--call-timeout-ms" ->
                            callTimeout = Integer.parseInt(value(args, ++i, arg));
                    case "--log-level" -> logLevel = value(args, ++i, arg);
                    case "--peers" -> {
                        for (String entry : value(args, ++i, arg).split(",")) {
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
                                + " [--peers a@host:port,...] [--log-level INFO|DEBUG|WARN|ERROR]");
            }
            NodeLogging.parseLevel(logLevel);
            return new Options(id, port, failureTimeout, callTimeout, peers, logLevel);
        }

        private static String value(String[] args, int index, String option) {
            if (index >= args.length) {
                throw new IllegalArgumentException("missing value for " + option);
            }
            return args[index];
        }
    }
}
