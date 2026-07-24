package de.tabmates.server.user.service.deletion

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.infra.database.repositories.PendingUserDeletionRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Publishes the account-deletion cascade and clears the durability marker once the event has been
 * sent. Invoked both from the AFTER_COMMIT fast path ([UserDeletionCommitListener]) and the
 * safety-net sweep ([PendingUserDeletionSweeper]); both call through the Spring proxy so the
 * REQUIRES_NEW transaction actually applies. If the send fails (e.g. broker unreachable) the marker
 * is kept and the sweep retries. Idempotent: the downstream consumers tolerate redelivery, and a
 * missing marker (already cleared) is a no-op delete.
 */
@Component
class UserDeletionCascadePublisher(
    private val eventPublisher: EventPublisher,
    private val pendingUserDeletionRepository: PendingUserDeletionRepository,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun publishAndClear(
        userId: UserId,
        username: String,
    ) {
        val published =
            eventPublisher.publish(
                UserEvent.Deleted(userId = userId, username = username),
            )
        if (published) {
            pendingUserDeletionRepository.deleteById(userId)
        } else {
            logger.warn(
                "UserEvent.Deleted for {} could not be sent; keeping marker for the deletion sweep",
                userId,
            )
        }
    }
}
