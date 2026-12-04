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

    /**
     * Internal opcode (never issued by a caller, never stored in a key): carries a full entry
     * snapshot in {@code StoreOp.delta} so the receiving replica can merge the resulting state
     * (not re-apply the raw op). Keeping the state inside a {@code StoreOp} means the op's
     * {@code StoreOpId} — and therefore its origin node — travels with it, so the receiver can
     * acknowledge directly to the accepting node with a {@code StoreOpAck}. See Task 12.
     */
    static final int APPLY_STATE = 8;

    private StoreOpcode() {
    }
}
