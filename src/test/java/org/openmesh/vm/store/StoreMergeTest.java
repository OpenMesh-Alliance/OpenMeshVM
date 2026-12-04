package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Merge semantics for the LWW metadata registers: the deadline register resolves by the deadline
 * HLC (not by magnitude), and the key-level tombstone resolves by the liveness HLC (not by "remote
 * wins"). A legacy state without the {@link EntryState} envelope is merged conservatively.
 */
class StoreMergeTest {

    private static final class TestClock implements LongSupplier {
        private long now;

        TestClock(long startMillis) {
            this.now = startMillis;
        }

        @Override
        public long getAsLong() {
            return now;
        }

        void advance(long millis) {
            now += millis;
        }
    }

    private static StoreOptions options() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void expireAndPersistConvergeAcrossReplicas() {
        TestClock clock = new TestClock(1_000_000);
        KeyspaceBackend r1 = new KeyspaceBackend("a", 1L, options(), clock);
        KeyspaceBackend r2 = new KeyspaceBackend("b", 1L, options(), clock);

        r1.put(bytes("k"), bytes("v"));
        r2.merge(r1.snapshot(bytes("k")));

        // A later persist (newer HLC) undoes an earlier expire.
        r1.expire(bytes("k"), Duration.ofMillis(500));
        clock.advance(1000);
        r2.persist(bytes("k"));
        r1.merge(r2.snapshot(bytes("k")));
        r2.merge(r1.snapshot(bytes("k")));
        assertNull(r1.ttl(bytes("k")), "the newer persist clears the deadline on r1");
        assertNull(r2.ttl(bytes("k")), "the newer persist clears the deadline on r2");

        // A later expire (newer HLC) undoes an earlier persist.
        r1.persist(bytes("k"));
        clock.advance(1000);
        r2.expire(bytes("k"), Duration.ofMillis(500));
        r1.merge(r2.snapshot(bytes("k")));
        r2.merge(r1.snapshot(bytes("k")));
        assertNotNull(r1.ttl(bytes("k")), "the newer expire sets a deadline on r1");
        assertNotNull(r2.ttl(bytes("k")), "the newer expire sets a deadline on r2");
    }

    @Test
    void concurrentDeleteAndRecreateConverge() {
        TestClock clock = new TestClock(1_000_000);
        KeyspaceBackend r1 = new KeyspaceBackend("a", 1L, options(), clock);
        KeyspaceBackend r2 = new KeyspaceBackend("b", 1L, options(), clock);

        // A newer recreate beats an older delete, in both merge orders.
        r1.put(bytes("newer"), bytes("v1"));
        r2.merge(r1.snapshot(bytes("newer")));
        r1.delete(bytes("newer"));             // delete at T (older)
        clock.advance(1000);
        r2.put(bytes("newer"), bytes("v2"));   // recreate at T+1000 (newer)
        r2.merge(r1.snapshot(bytes("newer")));
        r1.merge(r2.snapshot(bytes("newer")));
        assertArrayEquals(bytes("v2"), r1.get(bytes("newer")));
        assertArrayEquals(bytes("v2"), r2.get(bytes("newer")));

        // An older recreate loses to a newer delete, in both merge orders.
        r1.put(bytes("older"), bytes("v1"));
        r2.merge(r1.snapshot(bytes("older")));
        r2.put(bytes("older"), bytes("v2"));   // recreate at T (older)
        clock.advance(1000);
        r1.delete(bytes("older"));             // delete at T+1000 (newer)
        r1.merge(r2.snapshot(bytes("older")));
        r2.merge(r1.snapshot(bytes("older")));
        assertNull(r1.get(bytes("older")), "the older recreate must lose on r1");
        assertNull(r2.get(bytes("older")), "the older recreate must lose on r2");
    }

    @Test
    void sameTypeRepairAdoptsHigherTypeHlc() {
        TestClock clock = new TestClock(1_000_000);
        KeyspaceBackend r1 = new KeyspaceBackend("a", 1L, options(), clock);
        KeyspaceBackend r2 = new KeyspaceBackend("b", 1L, options(), clock);
        KeyspaceBackend r3 = new KeyspaceBackend("c", 1L, options(), clock);
        byte[] key = bytes("k");

        // r1 creates BYTES at T1 = 1_000_000.
        r1.put(key, bytes("v1"));

        // r3 creates a COUNTER at T3 = 1_000_500: the delete+recreate stamp that lands in the gap.
        clock.advance(500);
        r3.incr(key, 1);

        // r2 creates BYTES at T2 = 1_001_000.
        clock.advance(500);
        r2.put(key, bytes("v2"));

        // A read repair pushes r2's same-type state (higher typeHlc) into r1.
        r1.mergeEntry(key, r2.snapshotFull(key));

        Hlc t2 = new Hlc(1_001_000, 0, "b");
        assertArrayEquals(bytes("v2"), r1.get(key), "the same-type value merge is unchanged");
        assertArrayEquals(t2.encode(), r1.snapshotFull(key).typeHlc,
                "the same-type repair adopts the higher typeHlc");

        // A later type change at T3 (inside the old gap) must resolve identically on both
        // replicas: because T3 < T2, both keep BYTES instead of one diverging to COUNTER.
        EntryState counter = r3.snapshotFull(key);
        r1.mergeEntry(key, counter);
        r2.mergeEntry(key, counter);
        assertArrayEquals(bytes("v2"), r1.get(key), "r1 rejects the older type change");
        assertArrayEquals(bytes("v2"), r2.get(key), "r2 rejects the older type change");
        assertArrayEquals(r1.snapshotFull(key).typeHlc, r2.snapshotFull(key).typeHlc,
                "both replicas resolve the type envelope identically");
    }

    @Test
    void stateMergeDoesNotResurrectTombstone() {
        TestClock clock = new TestClock(1_000_000);
        KeyspaceBackend backend = new KeyspaceBackend("a", 1L, options(), clock);

        backend.put(bytes("k"), bytes("v"));
        backend.delete(bytes("k"));

        // A legacy state (raw CRDT bytes, no envelope) must not clear the tombstone.
        WireMessage.StoreState legacy = new WireMessage.StoreState(
                0L, bytes("k"), CrdtType.BYTES.id(),
                new Hlc(1_000_000, 0, "b").encode(),
                LwwRegister.encode(new LwwRegister.Value(bytes("v2"), new Hlc(1_000_000, 0, "b"), false)),
                VersionVector.empty().encode(),
                StoreEntry.NO_DEADLINE);
        backend.merge(legacy);
        assertNull(backend.get(bytes("k")), "a legacy live state must not resurrect the tombstone");

        // A snapshot with a newer delete wins over a local live entry.
        KeyspaceBackend remote = new KeyspaceBackend("b", 1L, options(), clock);
        backend.put(bytes("k2"), bytes("v"));
        clock.advance(1000);
        remote.put(bytes("k2"), bytes("v"));
        remote.delete(bytes("k2"));                // delete at T+1000 (newer)
        backend.merge(remote.snapshot(bytes("k2")));
        assertNull(backend.get(bytes("k2")), "a newer delete must win over the local live entry");
    }
}
