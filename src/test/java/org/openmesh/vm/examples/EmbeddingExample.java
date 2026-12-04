package org.openmesh.vm.examples;

import java.time.Duration;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.runtime.NodeLogging;
import org.openmesh.vm.runtime.OpenMeshNode;

/**
 * The embedding sample from {@code README.md}, kept compilable.
 *
 * <p>Start a second node {@code b} on port 7002 before running this; otherwise the migration waits
 * for the configured call timeout. The sample is compiled with the tests but is not executed by
 * them.</p>
 */
public final class EmbeddingExample {

    private EmbeddingExample() {
    }

    public static void main(String[] args) {
        run();
    }

    static void run() {
        NodeLogging.install("INFO"); // deterministic <ISO-8601 UTC> <LEVEL> <message> output
        OpenMeshNode node = OpenMeshNode.builder("a", 7001)
                .peer("b", "127.0.0.1", 7002)
                .actorType("counter", CounterActor::new)
                .build();
        node.start();

        ActorId counter = node.createActor("counter-1", "counter", true);
        node.tell(counter, CounterActor.delta(5));
        long total = CounterActor.value(node.queryState(counter).state());
        node.flush(counter);          // barrier: replica acknowledged this version
        node.move(counter, "b");      // byte-identical migration
        byte[] answer = node.ask(counter, new byte[0], Duration.ofSeconds(5));
        System.out.println("counter-1 total: " + total
                + ", ask: " + CounterActor.value(answer));
        node.deleteActor(counter, Duration.ofSeconds(5));
        node.close();
    }
}
