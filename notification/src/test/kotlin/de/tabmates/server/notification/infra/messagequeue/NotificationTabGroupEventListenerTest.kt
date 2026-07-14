package de.tabmates.server.notification.infra.messagequeue

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.notification.api.websocket.NotificationStreamHandler
import de.tabmates.server.notification.service.PushNotificationService
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

class NotificationTabGroupEventListenerTest {
    private val pushNotificationService = mockk<PushNotificationService>()
    private val notificationStreamHandler = mockk<NotificationStreamHandler>(relaxed = true)

    private val listener =
        NotificationTabGroupEventListener(
            pushNotificationService = pushNotificationService,
            notificationStreamHandler = notificationStreamHandler,
        )

    private val event =
        TabGroupEvent.EntryAdded(
            tabEntryId = UUID.randomUUID(),
            groupId = UUID.randomUUID(),
            groupName = "Rome Trip",
            entryKind = TabGroupEvent.EntryKind.EXPENSE,
            entryTitle = "Pizza",
            amount = BigDecimal("24.50"),
            currencyCode = "EUR",
            actorId = UUID.randomUUID(),
            actorUsername = "Anna",
            recipientUserIds = setOf(UUID.randomUUID()),
        )

    @Test
    fun `broadcasts to the stream and pushes over FCM on success`() {
        justRun { pushNotificationService.sendTabGroupEventNotifications(event) }

        listener.handleTabGroupEvent(event)

        verify { notificationStreamHandler.broadcast(event) }
        verify { pushNotificationService.sendTabGroupEventNotifications(event) }
    }

    @Test
    fun `still broadcasts to the stream when FCM push fails`() {
        every { pushNotificationService.sendTabGroupEventNotifications(event) } throws RuntimeException("FCM down")

        // Must not propagate: propagation would requeue the RabbitMQ message and re-deliver both channels.
        listener.handleTabGroupEvent(event)

        verify { notificationStreamHandler.broadcast(event) }
    }
}
