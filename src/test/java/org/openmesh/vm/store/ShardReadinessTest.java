package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ShardReadinessTest {

    @Test
    void everyShardStartsUnbootstrapped() {
        ShardReadiness readiness = new ShardReadiness(1024);
        for (int shard = 0; shard < 1024; shard++) {
            assertEquals(ShardReadiness.State.UNBOOTSTRAPPED, readiness.state(shard));
        }
        assertFalse(readiness.isReady(0));
    }

    @Test
    void syncingThenReady() {
        ShardReadiness readiness = new ShardReadiness(16);
        readiness.markSyncing(3);
        assertEquals(ShardReadiness.State.SYNCING, readiness.state(3));
        assertFalse(readiness.isReady(3));

        readiness.markReady(3);
        assertEquals(ShardReadiness.State.READY, readiness.state(3));
        assertTrue(readiness.isReady(3));
    }

    @Test
    void resetReturnsToUnbootstrapped() {
        ShardReadiness readiness = new ShardReadiness(16);
        readiness.markReady(5);
        assertTrue(readiness.isReady(5));

        readiness.reset(5);
        assertEquals(ShardReadiness.State.UNBOOTSTRAPPED, readiness.state(5));
        assertFalse(readiness.isReady(5));
    }

    @Test
    void shardsAreIndependent() {
        ShardReadiness readiness = new ShardReadiness(8);
        readiness.markReady(1);
        readiness.markSyncing(2);

        assertTrue(readiness.isReady(1));
        assertEquals(ShardReadiness.State.SYNCING, readiness.state(2));
        assertEquals(ShardReadiness.State.UNBOOTSTRAPPED, readiness.state(3));
    }

    @Test
    void boundsAreEnforced() {
        ShardReadiness readiness = new ShardReadiness(16);
        assertThrows(IllegalArgumentException.class, () -> readiness.state(-1));
        assertThrows(IllegalArgumentException.class, () -> readiness.state(16));
        assertThrows(IllegalArgumentException.class, () -> readiness.markSyncing(16));
        assertThrows(IllegalArgumentException.class, () -> readiness.markReady(-1));
        assertThrows(IllegalArgumentException.class, () -> readiness.reset(16));
        assertThrows(IllegalArgumentException.class, () -> new ShardReadiness(0));
    }
}
