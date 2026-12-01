package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CollectionKeyTest {

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void namespaceBytesKeepEveryKeyKindDistinct() {
        byte[] collection = utf8("user:42");
        byte[] field = utf8("name");
        byte[] position = LseqPosition.initial();
        byte[] id = utf8("a");

        byte[] plain = CollectionKeys.plain(collection);
        byte[] mapEntry = CollectionKeys.mapEntry(collection, 0L, field);
        byte[] listElement = CollectionKeys.listElement(collection, 0L, position, id);
        byte[] indexBucket = CollectionKeys.indexBucket(collection, 0L, 3);
        byte[] meta = CollectionKeys.meta(collection);

        assertEquals((byte) 0x01, plain[0]);
        assertEquals((byte) 0x02, mapEntry[0]);
        assertEquals((byte) 0x03, listElement[0]);
        assertEquals((byte) 0x04, meta[0]);
        assertEquals((byte) 0x05, indexBucket[0]);

        byte[][] all = {plain, mapEntry, listElement, indexBucket, meta};
        for (int i = 0; i < all.length; i++) {
            for (int j = i + 1; j < all.length; j++) {
                assertFalse(Arrays.equals(all[i], all[j]),
                        "keys at " + i + " and " + j + " collide");
            }
        }
    }

    @Test
    void sameCollectionAndFieldIsStable() {
        byte[] collection = utf8("c");
        byte[] field = utf8("f");

        assertArrayEquals(CollectionKeys.mapEntry(collection, 7L, field),
                CollectionKeys.mapEntry(collection, 7L, field));
        assertArrayEquals(CollectionKeys.listElement(collection, 7L, utf8("p"), utf8("i")),
                CollectionKeys.listElement(collection, 7L, utf8("p"), utf8("i")));
        assertArrayEquals(CollectionKeys.indexBucket(collection, 7L, 2),
                CollectionKeys.indexBucket(collection, 7L, 2));
        assertArrayEquals(CollectionKeys.meta(collection), CollectionKeys.meta(collection));
    }

    @Test
    void differentGenerationOrFieldChangesTheKey() {
        byte[] collection = utf8("c");

        assertFalse(Arrays.equals(
                CollectionKeys.mapEntry(collection, 0L, utf8("f")),
                CollectionKeys.mapEntry(collection, 1L, utf8("f"))));
        assertFalse(Arrays.equals(
                CollectionKeys.mapEntry(collection, 0L, utf8("f")),
                CollectionKeys.mapEntry(collection, 0L, utf8("g"))));
        assertFalse(Arrays.equals(
                CollectionKeys.listElement(collection, 0L, utf8("p"), utf8("a")),
                CollectionKeys.listElement(collection, 0L, utf8("p"), utf8("b"))));
        assertFalse(Arrays.equals(
                CollectionKeys.listElement(collection, 0L, utf8("p"), utf8("a")),
                CollectionKeys.listElement(collection, 1L, utf8("p"), utf8("a"))));
        assertFalse(Arrays.equals(
                CollectionKeys.indexBucket(collection, 0L, 1),
                CollectionKeys.indexBucket(collection, 0L, 2)));
        assertFalse(Arrays.equals(
                CollectionKeys.indexBucket(collection, 0L, 1),
                CollectionKeys.indexBucket(collection, 1L, 1)));
    }

    @Test
    void membersRoundTrip() {
        byte[] position = {0, 1, (byte) 0xff};
        byte[] id = {9, 8};

        byte[] member = CollectionKeys.encodeMember(position, id);
        byte[][] decoded = CollectionKeys.decodeMember(member);

        assertEquals(2, decoded.length);
        assertArrayEquals(position, decoded[0]);
        assertArrayEquals(id, decoded[1]);

        byte[][] empty = CollectionKeys.decodeMember(
                CollectionKeys.encodeMember(new byte[0], new byte[0]));
        assertArrayEquals(new byte[0], empty[0]);
        assertArrayEquals(new byte[0], empty[1]);
    }

    @Test
    void bucketIsStableAndInRange() {
        byte[] member = CollectionKeys.encodeMember(utf8("p"), utf8("i"));
        int buckets = 16;

        int first = CollectionKeys.bucket(member, buckets);
        assertTrue(first >= 0 && first < buckets);
        assertEquals(first, CollectionKeys.bucket(member, buckets));
        assertEquals(Math.floorMod(Hashes.hash64(member), buckets), first);

        assertEquals(0, CollectionKeys.bucket(member, 1));
    }

    @Test
    void bucketRejectsNonPositiveCount() {
        byte[] member = utf8("m");
        assertThrows(IllegalArgumentException.class, () -> CollectionKeys.bucket(member, 0));
        assertThrows(IllegalArgumentException.class, () -> CollectionKeys.bucket(member, -1));
    }

    @Test
    void keysOverOneKibThrow() {
        byte[] big = new byte[1024];

        assertThrows(IllegalArgumentException.class, () -> CollectionKeys.plain(big));
        assertThrows(IllegalArgumentException.class,
                () -> CollectionKeys.mapEntry(utf8("c"), 0L, big));
        assertThrows(IllegalArgumentException.class,
                () -> CollectionKeys.listElement(utf8("c"), 0L, big, utf8("i")));
        assertThrows(IllegalArgumentException.class, () -> CollectionKeys.meta(big));

        // exactly at the cap is allowed: 1 namespace byte + 1023 bytes = 1024
        assertEquals(1024, CollectionKeys.plain(new byte[1023]).length);
    }

    @Test
    void metaRoundTripsTypeGenerationHeadTail() {
        byte[] head = {1, 2, 3};
        byte[] tail = {4, 5};

        CollectionMeta meta = new CollectionMeta(CrdtType.LIST, 42L, head, tail);
        CollectionMeta decoded = CollectionMeta.decode(meta.encode());

        assertEquals(CrdtType.LIST, decoded.type());
        assertEquals(42L, decoded.generation());
        assertArrayEquals(head, decoded.head());
        assertArrayEquals(tail, decoded.tail());

        CollectionMeta mapMeta = new CollectionMeta(CrdtType.MAP, 0L, null, null);
        CollectionMeta mapDecoded = CollectionMeta.decode(mapMeta.encode());
        assertEquals(CrdtType.MAP, mapDecoded.type());
        assertEquals(0L, mapDecoded.generation());
        assertEquals(null, mapDecoded.head());
        assertEquals(null, mapDecoded.tail());
    }

    @Test
    void metaDistinguishesNullAndEmptyHeadTail() {
        CollectionMeta nulls = new CollectionMeta(CrdtType.LIST, 1L, null, null);
        CollectionMeta empties = new CollectionMeta(CrdtType.LIST, 1L, new byte[0], new byte[0]);

        CollectionMeta nullDecoded = CollectionMeta.decode(nulls.encode());
        CollectionMeta emptyDecoded = CollectionMeta.decode(empties.encode());

        assertEquals(null, nullDecoded.head());
        assertEquals(null, nullDecoded.tail());
        assertArrayEquals(new byte[0], emptyDecoded.head());
        assertArrayEquals(new byte[0], emptyDecoded.tail());
    }

    @Test
    void metaRejectsNonCollectionTypes() {
        assertThrows(IllegalArgumentException.class,
                () -> new CollectionMeta(CrdtType.BYTES, 0L, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CollectionMeta(CrdtType.COUNTER, 0L, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CollectionMeta(CrdtType.SET, 0L, null, null));
    }

    @Test
    void metaDefensivelyCopiesHeadAndTail() {
        byte[] head = {1, 2, 3};
        byte[] tail = {4, 5};
        CollectionMeta meta = new CollectionMeta(CrdtType.LIST, 0L, head, tail);

        head[0] = 9;
        tail[1] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, meta.head());
        assertArrayEquals(new byte[] {4, 5}, meta.tail());

        byte[] copy = meta.head();
        copy[2] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, meta.head());
    }
}
