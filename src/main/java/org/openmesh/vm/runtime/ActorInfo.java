package org.openmesh.vm.runtime;

import org.openmesh.vm.api.ActorId;

/** Point-in-time view of one locally owned actor. */
public record ActorInfo(ActorId actor, String type, boolean durable, long version,
                        int mailboxDepth, String replicaNode, long epoch, int capacity) {
}
