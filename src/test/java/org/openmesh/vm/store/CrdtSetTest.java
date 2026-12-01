package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class CrdtSetTest {

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertMembers(OrSet set, String... expected) {
        List<byte[]> actual = set.members();
        assertEquals(expected.length, actual.size());
        for (int i = 0; i < expected.length; i++) {
            assertArrayEquals(bytes(expected[i]), actual.get(i));
        }
    }

    @Test
    void anUnobservedAddSurvivesAnObservedRemove() {
        byte[] member = bytes("member");
        OrSet a = OrSet.empty().add(member, "node-a", 1).remove(member);
        OrSet b = OrSet.empty().add(member, "node-b", 1);

        assertEquals(0, a.members().size());
        assertMembers(a.merge(b), "member");
        assertMembers(b.merge(a), "member");
        assertEquals(a.merge(b), b.merge(a));
    }

    @Test
    void removeRecordsEveryObservedDot() {
        byte[] member = bytes("member");
        OrSet observed = OrSet.empty()
                .add(member, "node-a", 1)
                .add(member, "node-b", 2);
        assertMembers(observed, "member");

        OrSet removed = observed.remove(member);

        assertEquals(0, removed.members().size());
        assertEquals(0, removed.merge(observed).members().size());
        assertEquals(0, observed.merge(removed).members().size());
    }

    @Test
    void aFreshAddAfterRemovalWins() {
        byte[] member = bytes("member");
        OrSet removed = OrSet.empty().add(member, "node-a", 1).remove(member);
        OrSet readded = removed.add(member, "node-b", 2);

        assertMembers(readded, "member");
        assertMembers(removed.merge(readded), "member");
    }

    @Test
    void removingAnAbsentMemberAndAddingTheSameDotAreNoOps() {
        OrSet set = OrSet.empty().add(bytes("a"), "node-a", 1);

        assertSame(set, set.remove(bytes("missing")));
        assertSame(set, set.add(bytes("a"), "node-a", 1));
        assertMembers(set, "a");
    }

    @Test
    void duplicateMergeIsIdempotent() {
        OrSet a = OrSet.empty().add(bytes("a"), "node-a", 1);
        OrSet b = OrSet.empty()
                .add(bytes("b"), "node-b", 1)
                .add(bytes("a"), "node-b", 2);
        OrSet merged = a.merge(b);

        assertEquals(merged, merged.merge(merged));
        assertEquals(merged, merged.merge(b));
        assertEquals(merged, a.merge(merged));
        assertMembers(merged, "a", "b");
    }

    @Test
    void encodeDecodeRoundTripsTheAddsAndRemoves() {
        OrSet set = OrSet.empty()
                .add(bytes("alpha"), "node-a", 1)
                .add(bytes("beta"), "node-a", 2)
                .add(bytes("beta"), "node-b", 3)
                .add(bytes("gamma"), "node-b", 4)
                .remove(bytes("beta"));

        OrSet decoded = OrSet.decode(set.encode());

        assertEquals(set, decoded);
        assertMembers(decoded, "alpha", "gamma");
    }

    @Test
    void decodeKeepsRemovedDotsRemoved() {
        byte[] member = bytes("member");
        OrSet removed = OrSet.empty().add(member, "node-a", 1).remove(member);

        OrSet decoded = OrSet.decode(removed.encode());

        assertEquals(0, decoded.members().size());
        assertEquals(0, decoded.merge(OrSet.empty().add(member, "node-a", 1)).members().size());
    }

    @Test
    void membersAndStoredBytesAreDefensiveCopies() {
        byte[] member = bytes("member");
        OrSet set = OrSet.empty().add(member, "node-a", 1);

        member[0] = 'X';
        assertMembers(set, "member");

        byte[] returned = set.members().get(0);
        returned[0] = 'X';
        assertMembers(set, "member");
    }

    @Test
    void decodeRejectsMalformedInput() {
        byte[] encoded = OrSet.empty().add(bytes("a"), "node-a", 1).encode();

        assertThrows(IllegalArgumentException.class, () -> OrSet.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> OrSet.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> OrSet.decode(Arrays.copyOf(encoded, encoded.length + 1)));
    }

    @Test
    void addRejectsInvalidMembersAndDots() {
        assertThrows(NullPointerException.class, () -> OrSet.empty().add(null, "node-a", 1));
        assertThrows(IllegalArgumentException.class,
                () -> OrSet.empty().add(bytes("a"), "", 1));
        assertThrows(IllegalArgumentException.class,
                () -> OrSet.empty().add(bytes("a"), "   ", 1));
        assertThrows(IllegalArgumentException.class,
                () -> OrSet.empty().add(bytes("a"), "node-a", -1));
        assertThrows(IllegalArgumentException.class, () -> OrSet.empty().add(bytes("a"),
                "o".repeat(VersionVector.MAX_ORIGIN_KEY_BYTES + 1), 1));
    }
}
