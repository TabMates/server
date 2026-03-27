package de.tabmates.server.notification.infra.messagequeue

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.MessageQueues
import de.tabmates.server.notification.service.PushNotificationService
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class NotificationTabGroupEventListener(
    private val pushNotificationService: PushNotificationService,
) {
    @RabbitListener(queues = [MessageQueues.NOTIFICATION_TABGROUP_EVENTS])
    @Transactional
    fun handleTabGroupEvent(event: TabGroupEvent) {
        when (event) {
            is TabGroupEvent.NewEntry -> {
                pushNotificationService.sendNewTabEntryNotifications(
                    recipientUserIds = event.userIdsInGroup.toList(),
                    creatorUserId = event.creatorId,
                    creatorUsername = event.creatorUsername,
                    groupId = event.groupId,
                )
            }
        }
    }
}
