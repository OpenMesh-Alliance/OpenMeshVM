package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

class SnapshotCopyTest {

    @Test
    void publicSnapshotsCopyTheirInputButTrustedPathsDoNot() {
        byte[] source = {1, 2, 3};
        StateSnapshot publicSnapshot = new StateSnapshot(ActorId.of("a"), "a", 1, source, 0);
        assertNotSame(source, publicSnapshot.state());
        assertArrayEquals(source, publicSnapshot.state());

        byte[] owned = {4, 5, 6};
        StateSnapshot trusted = StateSnapshot.trusted(ActorId.of("a"), "a", 1, owned, 0);
        assertSame(owned, trusted.state());
    }

    @Test
    void replicaDataTakesOwnershipOfTheDecodedArray() {
        byte[] decoded = {7, 8, 9};
        ReplicaData data = new ReplicaData(ActorId.of("a"), "a", 1, true, "counter",
                1, 1, decoded, List.of());
        assertSame(decoded, data.state());
    }
}
