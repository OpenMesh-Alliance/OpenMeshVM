package org.openmesh.vm.api;

/** UTF-8 measurement shared by the wire codec and the mailbox byte budgets. */
public final class Utf8 {

    private Utf8() {
    }

    /** Number of UTF-8 bytes the string encodes to, without allocating the array. */
    public static int encodedLength(String value) {
        int length = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            length += codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            i += Character.charCount(codePoint);
        }
        return length;
    }
}
