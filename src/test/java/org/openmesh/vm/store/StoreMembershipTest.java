package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class StoreMembershipTest {

    private static final Set<String> PEERS = Set.of("b", "c", "d");

    @Test
    void storeEpochIsPositiveAndStable() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        long epoch = membership.storeEpoch();
        assertTrue(epoch > 0);
        assertEquals(epoch, membership.storeEpoch());
    }

    @Test
    void aPeerIsDisabledUntilAMatchingHello() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        assertEquals(Set.of("a"), membership.storeEnabledNodes());
        assertEquals(Set.of("a"), membership.liveStoreNodes());

        // Alive on the wire but not yet hello'd: still not store-enabled.
        membership.tick(Set.of("b", "c", "d"), Set.of());
        assertEquals(Set.of("a"), membership.storeEnabledNodes());
        assertEquals(Set.of("a"), membership.liveStoreNodes());

        membership.onHello("b", 42L, 3, 1024);
        assertEquals(Set.of("a", "b"), membership.storeEnabledNodes());
        assertEquals(Set.of("a", "b"), membership.liveStoreNodes());
    }

    @Test
    void aMismatchedTopologyExcludesThePeer() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);

        membership.onHello("b", 1L, 5, 1024);
        assertEquals(Set.of("a"), membership.storeEnabledNodes());

        membership.onHello("b", 1L, 3, 512);
        assertEquals(Set.of("a"), membership.storeEnabledNodes());

        membership.onHello("b", 1L, 3, 1024);
        assertEquals(Set.of("a", "b"), membership.storeEnabledNodes());
    }

    @Test
    void aDeadSameEpochPeerIsFencedOnReHello() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        membership.onHello("b", 7L, 3, 1024);
        membership.onTimeout("b");
        assertFalse(membership.liveStoreNodes().contains("b"));

        membership.onHello("b", 7L, 3, 1024);
        assertTrue(membership.fenced("b"));
        assertTrue(membership.takeFenced().contains("b"));
        assertTrue(membership.takeFenced().isEmpty());
        assertTrue(membership.liveStoreNodes().contains("b"));
    }

    @Test
    void aNewEpochIsARestart() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        membership.onHello("b", 7L, 3, 1024);
        membership.onHello("b", 9L, 3, 1024);
        assertTrue(membership.takeRestarted().contains("b"));
        assertFalse(membership.fenced("b"));
    }

    @Test
    void deadThenNewEpochIsRestartNotFence() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        membership.onHello("b", 7L, 3, 1024);
        membership.onTimeout("b");
        membership.onHello("b", 8L, 3, 1024);

        assertTrue(membership.takeRestarted().contains("b"));
        assertTrue(membership.takeFenced().isEmpty());
        assertFalse(membership.fenced("b"));
    }

    @Test
    void aShortReconnectIsNeitherFencedNorRestarted() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        membership.onHello("b", 7L, 3, 1024);
        // b drops off the live view but is never declared dead.
        membership.tick(Set.of(), Set.of());
        assertFalse(membership.liveStoreNodes().contains("b"));

        membership.onHello("b", 7L, 3, 1024);
        assertTrue(membership.takeFenced().isEmpty());
        assertTrue(membership.takeRestarted().isEmpty());
        assertTrue(membership.liveStoreNodes().contains("b"));
    }

    @Test
    void excludingAPeerDropsItFromLiveAndKeepsEpochForFence() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);

        membership.onHello("b", 1L, 3, 1024);
        assertTrue(membership.liveStoreNodes().contains("b"));

        // Exclusion drops b from the ring but keeps its epoch and lifecycle observations.
        membership.exclude("b");
        assertFalse(membership.liveStoreNodes().contains("b"));

        // Declared dead while excluded: a re-hello with the same epoch is a fence, not a restart.
        membership.tick(Set.of("c", "d"), Set.of("b"));
        membership.onHello("b", 1L, 3, 1024);
        assertTrue(membership.fenced("b"));
        assertTrue(membership.takeRestarted().isEmpty());

        // Excluded again: a re-hello with a newer epoch is a restart (the epoch was retained).
        membership.exclude("b");
        membership.onHello("b", 2L, 3, 1024);
        assertTrue(membership.takeRestarted().contains("b"));
    }

    @Test
    void takeFencedAndTakeRestartedDrain() {
        StoreMembership membership = new StoreMembership("a", Set.of("b", "c"), 1024, 3);
        membership.onHello("b", 1L, 3, 1024);
        membership.onHello("c", 2L, 3, 1024);

        membership.onTimeout("b");
        membership.onHello("b", 1L, 3, 1024);
        membership.onHello("c", 3L, 3, 1024);

        assertEquals(Set.of("b"), membership.takeFenced());
        assertTrue(membership.takeFenced().isEmpty());
        assertEquals(Set.of("c"), membership.takeRestarted());
        assertTrue(membership.takeRestarted().isEmpty());
    }

    @Test
    void liveStoreNodesExcludesDeadAndDisabledPeers() {
        StoreMembership membership = new StoreMembership("a", PEERS, 1024, 3);
        membership.onHello("b", 1L, 3, 1024);
        membership.onHello("c", 2L, 3, 1024);
        membership.tick(Set.of("b", "c", "d"), Set.of());
        assertEquals(Set.of("a", "b", "c"), membership.liveStoreNodes());

        membership.onTimeout("b");
        assertEquals(Set.of("a", "c"), membership.liveStoreNodes());

        // A later tick lists b as alive again, but the death sticks until a re-hello.
        membership.tick(Set.of("b", "c"), Set.of());
        assertEquals(Set.of("a", "c"), membership.liveStoreNodes());

        // d is alive on the wire but never hello'd, so it is not a store node.
        assertFalse(membership.liveStoreNodes().contains("d"));
    }
}
