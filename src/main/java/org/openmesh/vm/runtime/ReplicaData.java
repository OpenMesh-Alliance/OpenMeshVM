package org.openmesh.vm.runtime;

import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

/** Last acknowledged snapshot held by a replica node. */
record ReplicaData(ActorId actor, String ownerNode, long epoch, boolean durable, String type,
                   long version, long mailboxVersion, byte[] state, List<Message> mailbox) {

    ReplicaData {
        state = state.clone();
        mailbox = List.copyOf(mailbox);
    }

    @Override
    public byte[] state() {
        return state.clone();
    }
}
