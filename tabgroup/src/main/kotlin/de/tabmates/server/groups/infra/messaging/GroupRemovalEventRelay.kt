package de.tabmates.server.groups.infra.messaging

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.GroupParticipantRemovedEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Turns a committed removal into the two cross-module notifications it owes.
 *
 * The publish is deliberately outside the removing transaction. Handing these to the broker inline
 * would let a later flush or commit failure leave the group told that someone was removed while
 * their membership is still in the database — and would hold the activity feed's advisory lock for
 * the duration of broker I/O. `AFTER_COMMIT` means the messages only describe removals that
 * happened.
 *
 * Delivery past that point stays best-effort, as everywhere else: `EventPublisher` never throws and
 * a broker outage costs a notification, not the removal.
 */
@Component
class GroupRemovalEventRelay(
    private val eventPublisher: EventPublisher,
) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onParticipantRemoved(event: GroupParticipantRemovedEvent) {
        // Two events, not one: push content is rendered once per locale for a whole recipient set,
        // so addressing the removed user as "you" while everyone else reads a name requires
        // separate audiences. Each event validates its own — see TabGroupEvent.
        eventPublisher.publish(
            event =
                TabGroupEvent.ParticipantRemoved(
                    groupId = event.groupId,
                    groupName = event.groupName,
                    actorId = event.actorId,
                    actorUsername = event.actorUsername,
                    removedUserId = event.removedUserId,
                    removedUsername = event.removedUsername,
                    recipientUserIds = event.remainingParticipantIds,
                ),
        )
        eventPublisher.publish(
            event =
                TabGroupEvent.RemovedFromGroup(
                    groupId = event.groupId,
                    groupName = event.groupName,
                    actorId = event.actorId,
                    actorUsername = event.actorUsername,
                    removedUserId = event.removedUserId,
                    recipientUserIds = setOf(event.removedUserId),
                ),
        )
    }
}
