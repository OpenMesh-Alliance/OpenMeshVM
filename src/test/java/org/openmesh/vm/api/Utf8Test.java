package org.openmesh.vm.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class Utf8Test {

    @Test
    void countsEncodedBytesWithoutAllocating() {
        assertEquals(1, Utf8.encodedLength("a"));
        assertEquals(2, Utf8.encodedLength("ä"));
        assertEquals(3, Utf8.encodedLength("€"));
        assertEquals(4, Utf8.encodedLength("😀"));
        assertEquals(6, Utf8.encodedLength("aä€"));
        assertEquals(0, Utf8.encodedLength(""));
    }

    @Test
    void loneSurrogatesMatchTheEncoder() {
        String loneHigh = "a\uD800b";
        String loneLow = "\uDC00";
        assertEquals(loneHigh.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                Utf8.encodedLength(loneHigh));
        assertEquals(loneLow.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                Utf8.encodedLength(loneLow));
    }
}
