package de.tabmates.server.common.domain.events.user

import de.tabmates.server.common.domain.events.TabMatesEvent
import de.tabmates.server.common.domain.type.UserId
import java.time.Instant
import java.util.UUID

sealed class UserEvent(
    override val eventId: String = UUID.randomUUID().toString(),
    override val exchange: String = UserEventConstants.USER_EXCHANGE,
    override val occurredAt: Instant = Instant.now(),
) : TabMatesEvent {
    data class Created(
        val userId: UserId,
        val email: String,
        val username: String,
        val verificationToken: String,
        override val eventKey: String = UserEventConstants.USER_CREATED_KEY,
    ) : UserEvent(), TabMatesEvent

    data class Verified(
        val userId: UserId,
        val email: String,
        val username: String,
        override val eventKey: String = UserEventConstants.USER_VERIFIED,
    ) : UserEvent(), TabMatesEvent

    data class RequestResendVerification(
        val userId: UserId,
        val email: String,
        val username: String,
        val verificationToken: String,
        override val eventKey: String = UserEventConstants.USER_REQUEST_RESEND_VERIFICATION,
    ) : UserEvent(), TabMatesEvent

    data class RequestResetPassword(
        val userId: UserId,
        val email: String,
        val username: String,
        val passwordResetToken: String,
        val expiresInMinutes: Long,
        override val eventKey: String = UserEventConstants.USER_REQUEST_RESET_PASSWORD,
    ) : UserEvent(), TabMatesEvent

    data class AnonymousUserCreated(
        val userId: UserId,
        val username: String,
        override val eventKey: String = UserEventConstants.USER_ANONYMOUS_CREATED,
    ) : UserEvent(), TabMatesEvent

    data class UsernameUpdated(
        val userId: UserId,
        val oldUsername: String,
        val newUsername: String,
        override val eventKey: String = UserEventConstants.USER_USERNAME_UPDATED,
    ) : UserEvent(), TabMatesEvent

    data class AnonymousToRegisteredMigrated(
        val userId: UserId,
        val email: String,
        val username: String,
        val verificationToken: String,
        override val eventKey: String = UserEventConstants.USER_ANONYMOUS_TO_REGISTERED_MIGRATED,
    ) : UserEvent(), TabMatesEvent

    data class RequestEmailChange(
        val userId: UserId,
        val newEmail: String,
        val username: String,
        val verificationToken: String,
        override val eventKey: String = UserEventConstants.USER_REQUEST_EMAIL_CHANGE,
    ) : UserEvent(), TabMatesEvent

    data class EmailUpdated(
        val userId: UserId,
        val oldEmail: String,
        val newEmail: String,
        val username: String,
        override val eventKey: String = UserEventConstants.USER_EMAIL_UPDATED,
    ) : UserEvent(), TabMatesEvent

    data class Deleted(
        val userId: UserId,
        val username: String,
        override val eventKey: String = UserEventConstants.USER_DELETED,
    ) : UserEvent(), TabMatesEvent
}
