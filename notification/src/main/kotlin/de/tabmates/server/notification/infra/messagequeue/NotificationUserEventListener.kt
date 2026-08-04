package de.tabmates.server.notification.infra.messagequeue

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.infra.messagequeue.MessageQueues
import de.tabmates.server.notification.service.EmailService
import de.tabmates.server.notification.service.PushNotificationService
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration

@Component
class NotificationUserEventListener(
    private val emailService: EmailService,
    private val pushNotificationService: PushNotificationService,
) {
    @RabbitListener(queues = [MessageQueues.NOTIFICATION_USER_EVENTS])
    @Transactional
    fun handleUserEvent(event: UserEvent) {
        when (event) {
            is UserEvent.Created -> {
                emailService.sendVerificationEmail(
                    email = event.email,
                    username = event.username,
                    userId = event.userId,
                    token = event.verificationToken,
                )
            }

            is UserEvent.RequestResendVerification -> {
                emailService.sendVerificationEmail(
                    email = event.email,
                    username = event.username,
                    userId = event.userId,
                    token = event.verificationToken,
                )
            }

            is UserEvent.RequestResetPassword -> {
                emailService.sendPasswordResetEmail(
                    email = event.email,
                    username = event.username,
                    userId = event.userId,
                    token = event.passwordResetToken,
                    expiresIn = Duration.ofMinutes(event.expiresInMinutes),
                )
            }

            is UserEvent.RequestAnonymousMigration -> {
                emailService.sendMigrationVerificationEmail(
                    email = event.email,
                    username = event.username,
                    userId = event.userId,
                    token = event.verificationToken,
                )
            }

            is UserEvent.RequestEmailChange -> {
                emailService.sendEmailChangeVerification(
                    email = event.newEmail,
                    username = event.username,
                    userId = event.userId,
                    token = event.verificationToken,
                )
            }

            is UserEvent.EmailUpdated -> {
                emailService.sendEmailChangedNotice(
                    email = event.oldEmail,
                    username = event.username,
                    userId = event.userId,
                    newEmail = event.newEmail,
                )
            }

            is UserEvent.InactivityWarning -> {
                emailService.sendInactivityWarningEmail(
                    email = event.email,
                    username = event.username,
                    userId = event.userId,
                    lastSignedInAt = event.lastSignedInAt,
                    scheduledDeletionAt = event.scheduledDeletionAt,
                )
            }

            is UserEvent.Deleted -> {
                pushNotificationService.deleteAllDevicesForUser(event.userId)
            }

            // The migration itself needs no mail: the address was already confirmed by the link
            // that triggered it, and the user is looking at the result.
            is UserEvent.AnonymousToRegisteredMigrated,
            is UserEvent.Verified,
            is UserEvent.AnonymousUserCreated,
            is UserEvent.UsernameUpdated,
            -> {
                Unit
            }
        }
    }
}
