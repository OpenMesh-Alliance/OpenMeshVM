package org.openmesh.vm.api;

/** UTF-8 measurement shared by the wire codec and the mailbox byte budgets. */
public final class Utf8 {

    private Utf8() {
    }

    /**
     * Number of UTF-8 bytes the string encodes to, without allocating the array. An unpaired
     * surrogate encodes as a single replacement byte, matching {@code String.getBytes(UTF_8)}.
     */
    public static int encodedLength(String value) {
        int length = 0;
        for (int i = 0; i < value.length(); ) {
            char c = value.charAt(i);
            if (c < 0x80) {
                length += 1;
                i++;
            } else if (c < 0x800) {
                length += 2;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                length += 4;
                i += 2;
            } else if (Character.isSurrogate(c)) {
                length += 1;
                i++;
            } else {
                length += 3;
                i++;
            }
        }
        return length;
    }
}
