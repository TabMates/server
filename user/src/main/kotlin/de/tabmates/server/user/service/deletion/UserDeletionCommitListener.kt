package de.tabmates.server.user.service.deletion

import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Fast path for the account-deletion cascade: once the delete transaction has committed, publish the
 * AMQP event immediately. Lives in its own bean (separate from [UserDeletionCascadePublisher]) so the
 * call goes through the Spring proxy and the publisher's REQUIRES_NEW transaction takes effect.
 */
@Component
class UserDeletionCommitListener(
    private val cascadePublisher: UserDeletionCascadePublisher,
) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onUserDeletionCommitted(event: UserDeletionCommittedEvent) {
        cascadePublisher.publishAndClear(event.userId, event.username)
    }
}
