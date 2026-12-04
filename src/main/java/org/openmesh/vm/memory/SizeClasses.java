package org.openmesh.vm.memory;

/**
 * Fixed off-heap state sizes. A request is rounded up to the next class so a node needs one
 * allocator per class instead of one allocator per actor size.
 */
public final class SizeClasses {

    public static final int MIN = 1024;
    public static final int MAX = 4 * 1024 * 1024;

    private static final int[] CLASSES = {
            1024, 4 * 1024, 16 * 1024, 64 * 1024, 256 * 1024, 1024 * 1024, MAX
    };

    private SizeClasses() {
    }

    /** Returns the smallest class that holds {@code requested} bytes. */
    public static int capacityFor(int requested) {
        if (requested < 64) {
            throw new IllegalArgumentException("stateCapacity must be at least 64");
        }
        for (int capacity : CLASSES) {
            if (requested <= capacity) {
                return capacity;
            }
        }
        throw new IllegalArgumentException(
                "stateCapacity must be at most " + MAX + ", got " + requested);
    }

    /** The supported classes, in ascending order. */
    public static int[] classes() {
        return CLASSES.clone();
    }

    /** True when {@code capacity} is exactly one of the supported classes. */
    public static boolean isClass(int capacity) {
        for (int candidate : CLASSES) {
            if (candidate == capacity) {
                return true;
            }
        }
        return false;
    }
}
