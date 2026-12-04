package org.openmesh.vm.runtime;

import org.openmesh.vm.api.ActorId;

/**
 * Best-effort ownership and membership notifications. Callbacks run on one dispatcher thread;
 * {@link OpenMeshNode#placement(ActorId)} remains the source of truth.
 */
public interface NodeListener {

    default void onPlacement(ActorId actor, Placement placement) {
    }

    default void onPromotion(ActorId actor, long epoch) {
    }

    default void onActorRemoved(ActorId actor) {
    }

    default void onPeerUp(String nodeId) {
    }

    default void onPeerDown(String nodeId) {
    }
}
