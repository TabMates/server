package de.tabmates.server.notification.infra.messagequeue

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.MessageQueues
import de.tabmates.server.notification.api.websocket.NotificationStreamHandler
import de.tabmates.server.notification.service.PushNotificationService
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class NotificationTabGroupEventListener(
    private val pushNotificationService: PushNotificationService,
    private val notificationStreamHandler: NotificationStreamHandler,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [MessageQueues.NOTIFICATION_TABGROUP_EVENTS])
    @Transactional
    fun handleTabGroupEvent(event: TabGroupEvent) {
        // Deliver to connected desktop/web clients first: it is an in-memory push that cannot
        // requeue the event, so a subsequent FCM problem never robs stream clients of the frame.
        notificationStreamHandler.broadcast(event)

        // FCM push to registered devices (Android/iOS). Transient FCM errors are absorbed by the
        // push service's own retry queue; guard here so an unexpected failure can neither drop the
        // already-sent stream frames nor requeue (and thus duplicate) the whole event.
        try {
            pushNotificationService.sendTabGroupEventNotifications(event)
        } catch (e: Exception) {
            logger.error("FCM delivery failed for event ${event.eventKey} in group ${event.groupId}", e)
        }
    }
}
