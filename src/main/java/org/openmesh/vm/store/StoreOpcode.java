package org.openmesh.vm.store;

/**
 * Operation codes carried by {@code WireMessage.StoreOp} frames. The numeric value is the stable
 * wire value and must not change once assigned; the transport codec treats it as an opaque int.
 */
final class StoreOpcode {

    static final int PUT = 1;
    static final int DELETE = 2;
    static final int INCR = 3;
    static final int SET_ADD = 4;
    static final int SET_REMOVE = 5;
    static final int EXPIRE = 6;
    static final int PERSIST = 7;

    private StoreOpcode() {
    }
}
