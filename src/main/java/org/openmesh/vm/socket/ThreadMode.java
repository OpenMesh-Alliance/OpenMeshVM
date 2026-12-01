package org.openmesh.vm.socket;

/**
 * Which kind of thread runs one connection.
 *
 * <p>{@link #PLATFORM} is the default because two virtual threads parking on one socket could
 * lose a wakeup on JDK 25 (see {@code issues/BUG-048-jdk25-flush-stall.md}). This library hands a
 * whole connection to one thread, which is not that shape, but the failure is silent, so the
 * virtual mode must be chosen, not inherited.</p>
 */
public enum ThreadMode {
    PLATFORM,
    VIRTUAL
}
