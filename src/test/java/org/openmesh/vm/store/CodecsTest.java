package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CodecsTest {

    enum Kind {
        ALPHA, BETA,
    }

    record Inner(int x, String label) {
    }

    record Sample(int count, String name, byte[] payload, Kind kind, UUID id, Inner inner) {
    }

    record Bad(List<String> items) {
    }

    record IntArray(int[] values) {
    }

    record Node(Node next) {
    }

    record Pair(NodeRef ref) {
    }

    record NodeRef(Pair pair) {
    }

    @Test
    void utf8RoundTrips() {
        ValueCodec<String> codec = Codecs.utf8();
        assertEquals("hello", codec.decode(codec.encode("hello")));
        assertEquals("caf\u00e9 \u2615 \u4e16\u754c", codec.decode(codec.encode("caf\u00e9 \u2615 \u4e16\u754c")));
        assertEquals("", codec.decode(codec.encode("")));
    }

    @Test
    void longValueRoundTrips() {
        ValueCodec<Long> codec = Codecs.longValue();
        assertEquals(42L, codec.decode(codec.encode(42L)));
        assertEquals(Long.MIN_VALUE, codec.decode(codec.encode(Long.MIN_VALUE)));
        assertEquals(Long.MAX_VALUE, codec.decode(codec.encode(Long.MAX_VALUE)));
        assertEquals(0L, codec.decode(codec.encode(0L)));
    }

    @Test
    void bytesRoundTrips() {
        ValueCodec<byte[]> codec = Codecs.bytes();
        assertArrayEquals(new byte[] {1, 2, 3}, codec.decode(codec.encode(new byte[] {1, 2, 3})));
        assertArrayEquals(new byte[0], codec.decode(codec.encode(new byte[0])));
    }

    @Test
    void longAndUtf8KeysRoundTrip() {
        KeyCodec<Long> longKey = Codecs.longKeys();
        KeyCodec<String> utf8Key = Codecs.utf8Keys();
        KeyCodec<byte[]> bytesKey = Codecs.bytesKeys();

        assertEquals(7L, longKey.decode(longKey.encode(7L)));
        assertEquals("key-\u00e9", utf8Key.decode(utf8Key.encode("key-\u00e9")));
        assertArrayEquals(new byte[] {9}, bytesKey.decode(bytesKey.encode(new byte[] {9})));
    }

    @Test
    void recordRoundTripsAllSupportedComponentTypes() {
        ValueCodec<Sample> codec = Codecs.record(Sample.class);
        Sample sample = new Sample(
                42,
                "hello",
                new byte[] {1, 2, 3, -1},
                Kind.BETA,
                UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
                new Inner(7, "nested"));

        Sample decoded = codec.decode(codec.encode(sample));

        assertEquals(sample.count(), decoded.count());
        assertEquals(sample.name(), decoded.name());
        assertArrayEquals(sample.payload(), decoded.payload());
        assertEquals(sample.kind(), decoded.kind());
        assertEquals(sample.id(), decoded.id());
        assertEquals(sample.inner(), decoded.inner());
    }

    @Test
    void unsupportedComponentTypeRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> Codecs.record(Bad.class));
        assertThrows(IllegalArgumentException.class, () -> Codecs.record(IntArray.class));
    }

    @Test
    void nullComponentRejectedAtEncode() {
        ValueCodec<Sample> codec = Codecs.record(Sample.class);
        assertThrows(IllegalArgumentException.class,
                () -> codec.encode(new Sample(1, null, null, null, null, null)));
    }

    @Test
    void encodedSizeIsBoundedByMaxValueBytes() {
        ValueCodec<Sample> codec = Codecs.record(Sample.class);
        Sample sample = new Sample(
                1,
                "size",
                new byte[64],
                Kind.ALPHA,
                UUID.randomUUID(),
                new Inner(1, "x"));

        byte[] encoded = codec.encode(sample);

        assertTrue(encoded.length <= StoreOptions.builder().build().maxValueBytes());
        assertTrue(encoded.length < 256);
    }

    @Test
    void selfReferentialRecordIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Codecs.record(Node.class));
        assertThrows(IllegalArgumentException.class, () -> Codecs.record(Pair.class));
    }
}
