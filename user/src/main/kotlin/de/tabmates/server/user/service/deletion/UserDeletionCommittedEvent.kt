package de.tabmates.server.user.service.deletion

import de.tabmates.server.common.domain.type.UserId

/**
 * In-process Spring [org.springframework.context.ApplicationEvent] payload published inside the
 * account-deletion transaction. Its [org.springframework.transaction.event.TransactionalEventListener]
 * fires only AFTER_COMMIT, so the AMQP cascade is never published for a delete that rolled back.
 */
data class UserDeletionCommittedEvent(
    val userId: UserId,
    val username: String,
)
