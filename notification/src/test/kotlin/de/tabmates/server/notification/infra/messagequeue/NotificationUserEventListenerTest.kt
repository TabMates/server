package de.tabmates.server.notification.infra.messagequeue

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.notification.service.EmailService
import de.tabmates.server.notification.service.PushNotificationService
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class NotificationUserEventListenerTest {
    private val emailService = mockk<EmailService>(relaxed = true)
    private val pushNotificationService = mockk<PushNotificationService>(relaxed = true)

    private val listener =
        NotificationUserEventListener(
            emailService = emailService,
            pushNotificationService = pushNotificationService,
        )

    private val userId: UUID = UUID.randomUUID()

    @Test
    fun `an inactivity warning is mailed with both dates in the right order`() {
        // Deliberately far apart and on opposite sides of now: lastSignedInAt and
        // scheduledDeletionAt are both Instants sitting next to each other in the signature, so a
        // transposition compiles cleanly and would mail "you last signed in" with a future date.
        val lastSignedInAt = Instant.now().minus(701, ChronoUnit.DAYS)
        val scheduledDeletionAt = Instant.now().plus(29, ChronoUnit.DAYS)

        listener.handleUserEvent(
            UserEvent.InactivityWarning(
                userId = userId,
                email = "dormant@example.com",
                username = "alice",
                lastSignedInAt = lastSignedInAt,
                scheduledDeletionAt = scheduledDeletionAt,
            ),
        )

        verify(exactly = 1) {
            emailService.sendInactivityWarningEmail(
                email = "dormant@example.com",
                username = "alice",
                userId = userId,
                lastSignedInAt = lastSignedInAt,
                scheduledDeletionAt = scheduledDeletionAt,
            )
        }
    }

    @Test
    fun `an inactivity warning sends no push`() {
        listener.handleUserEvent(
            UserEvent.InactivityWarning(
                userId = userId,
                email = "dormant@example.com",
                username = "alice",
                lastSignedInAt = Instant.now().minus(701, ChronoUnit.DAYS),
                scheduledDeletionAt = Instant.now().plus(29, ChronoUnit.DAYS),
            ),
        )

        // The account still exists; nothing about their devices has changed yet.
        verify(exactly = 0) { pushNotificationService.deleteAllDevicesForUser(any()) }
    }

    @Test
    fun `a deletion drops every device and mails nothing`() {
        justRun { pushNotificationService.deleteAllDevicesForUser(userId) }

        listener.handleUserEvent(UserEvent.Deleted(userId = userId, username = "alice"))

        verify(exactly = 1) { pushNotificationService.deleteAllDevicesForUser(userId) }
        verify(exactly = 0) { emailService.sendInactivityWarningEmail(any(), any(), any(), any(), any()) }
    }
}
