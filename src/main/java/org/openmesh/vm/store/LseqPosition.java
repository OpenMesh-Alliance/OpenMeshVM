package org.openmesh.vm.store;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Objects;

/**
 * Sortable fractional list positions (LSEQ/Logoot style).
 *
 * <p>A position is a non-empty sequence of base-256 digits. Positions order by unsigned
 * lexicographic comparison, so {@code [1] < [1,0]} (a shorter position is a strict prefix). This
 * dense order lets {@link #between} always place a new position strictly between two neighbours
 * by appending digits when there is no room at the current depth.</p>
 *
 * <p>The digit choice adapts to depth: the first digit is the midpoint of the available range, so
 * an early insert leaves room on both sides; deeper digits bias toward the lower bound, which
 * keeps positions short while successive appends stay strictly increasing.</p>
 *
 * <p>A reserved virtual head sentinel {@code [0x00]} sits strictly below every element position.
 * Prepending ({@code left == null}) prefixes a {@code 0x00} byte, so before {@code [0x80]} comes
 * {@code [0x00, 0x80]}, before that {@code [0x00, 0x00, 0x80]}, and so on: an unbounded descending
 * chain that never reaches the sentinel. The sentinel itself is never emitted.</p>
 *
 * <p>{@link #between} is a pure function of its bounds, so two concurrent inserts into the same
 * gap produce the same position. The element id — carried outside the position — is the
 * deterministic tie-break, not part of the position. When no position exists between the given
 * bounds (the gap is exhausted), {@code between} throws {@link IllegalArgumentException}.</p>
 */
final class LseqPosition {

    private static final int BASE = 256;
    private static final int MIN_DIGIT = -1;
    private static final int MAX_DIGIT = BASE;

    /** Reserved virtual head position; strictly below every element position. */
    private static final byte HEAD_SENTINEL = 0x00;

    private LseqPosition() {
    }

    /** Returns the initial position, a single balanced digit. */
    static byte[] initial() {
        return new byte[] {(byte) 0x80};
    }

    /**
     * Returns a position strictly between {@code left} and {@code right}.
     *
     * <p>A {@code null} {@code left} means prepend, bounded below by the reserved head sentinel
     * {@code [0x00]}; a {@code null} {@code right} means append (no upper bound); both
     * {@code null} returns {@link #initial()}. When both are given, {@code left} must sort
     * strictly before {@code right}.</p>
     */
    static byte[] between(byte[] left, byte[] right) {
        if (left == null && right == null) {
            return initial();
        }
        if (left != null && right != null && compare(left, right) >= 0) {
            throw new IllegalArgumentException("left must sort before right");
        }
        if (left == null) {
            return prepend(right);
        }

        boolean lowerTight = left != null;
        boolean upperTight = right != null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        while (true) {
            int depth = out.size();
            int lo = lowerDigit(left, lowerTight, depth);
            int hi = upperDigit(right, upperTight, depth);

            if (lo + 1 < hi) {
                out.write(pickDigit(lo, hi, depth));
                return out.toByteArray();
            }
            if (lo == hi) {
                // Common digit on both sides: copy it and descend.
                out.write(lo);
                continue;
            }
            // Adjacent digits (hi == lo + 1): no integer fits between at this depth.
            if (lo >= 0) {
                // Copy the lower digit; the result now sorts strictly below right.
                out.write(lo);
                upperTight = false;
                continue;
            }
            // lo == MIN_DIGIT and hi == 0: nothing sorts below the upper bound's zero here.
            // Copy the zero only if it becomes a strict prefix of right, i.e. right has more
            // digits below this level.
            if (right != null && depth + 1 < right.length) {
                out.write(0);
                return out.toByteArray();
            }
            throw new IllegalArgumentException("no position between the given bounds");
        }
    }

    /** Compares two positions by unsigned lexicographic order. */
    static int compare(byte[] left, byte[] right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        return Arrays.compareUnsigned(left, right);
    }

    /**
     * Returns a position strictly below {@code right} and strictly above the head sentinel
     * {@code [0x00]}, by prefixing a {@code 0x00} byte. Repeated prepends extend the leading run
     * of zeros, an unbounded descending chain that never reaches the sentinel.
     */
    private static byte[] prepend(byte[] right) {
        Objects.requireNonNull(right, "right");
        if (right.length == 0) {
            throw new IllegalArgumentException("no position before an empty position");
        }
        byte[] result = new byte[right.length + 1];
        result[0] = HEAD_SENTINEL;
        System.arraycopy(right, 0, result, 1, right.length);
        return result;
    }

    private static int lowerDigit(byte[] left, boolean lowerTight, int depth) {
        if (!lowerTight || depth >= left.length) {
            // No lower bound: left is null, or the prefix so far already exceeds left.
            return MIN_DIGIT;
        }
        return left[depth] & 0xff;
    }

    private static int upperDigit(byte[] right, boolean upperTight, int depth) {
        if (!upperTight) {
            return MAX_DIGIT;
        }
        if (depth >= right.length) {
            // Matching right exactly and then continuing would exceed it.
            throw new IllegalArgumentException("no position between the given bounds");
        }
        return right[depth] & 0xff;
    }

    private static int pickDigit(int lo, int hi, int depth) {
        if (depth == 0) {
            return lo + (hi - lo) / 2;
        }
        return lo + 1;
    }
}
