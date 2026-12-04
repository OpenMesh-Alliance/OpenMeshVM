package org.openmesh.vm.runtime;

import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

/** Last acknowledged snapshot held by a replica node. */
record ReplicaData(ActorId actor, String ownerNode, long epoch, boolean durable, String type,
                   int stateCapacity, long version, long mailboxVersion, byte[] state,
                   List<Message> mailbox) {

    ReplicaData {
        mailbox = List.copyOf(mailbox);
    }

    /** Compatibility constructor for tests that predate per-actor capacity. */
    ReplicaData(ActorId actor, String ownerNode, long epoch, boolean durable, String type,
                long version, long mailboxVersion, byte[] state, List<Message> mailbox) {
        this(actor, ownerNode, epoch, durable, type, 1024, version, mailboxVersion, state,
                mailbox);
    }
}
