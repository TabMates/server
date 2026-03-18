package de.tabmates.server.notification.service

import de.tabmates.server.common.domain.exception.UnauthorizedException
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.notification.domain.exception.InvalidDeviceTokenException
import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.domain.model.PushNotification
import de.tabmates.server.notification.infra.database.entities.DeviceTokenEntity
import de.tabmates.server.notification.infra.database.mappers.toDeviceToken
import de.tabmates.server.notification.infra.database.mappers.toPlatformEntity
import de.tabmates.server.notification.infra.database.repositories.DeviceTokenRepository
import de.tabmates.server.notification.infra.pushnotification.FirebasePushNotificationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class PushNotificationService(
    private val deviceTokenRepository: DeviceTokenRepository,
    private val firebasePushNotificationService: FirebasePushNotificationService,
) {
    private val logger = LoggerFactory.getLogger(PushNotificationService::class.java)

    @Transactional
    fun registerDevice(
        userId: UserId,
        token: String,
        platform: DeviceToken.Platform,
    ): DeviceToken {
        val trimmedToken = token.trim()
        val existing = deviceTokenRepository.findByToken(trimmedToken)

        if (existing == null && !firebasePushNotificationService.isValidToken(trimmedToken)) {
            throw InvalidDeviceTokenException()
        }

        val entity =
            if (existing != null) {
                deviceTokenRepository.save(
                    existing.apply {
                        this.userId = userId
                    },
                )
            } else {
                deviceTokenRepository.save(
                    DeviceTokenEntity(
                        userId = userId,
                        token = trimmedToken,
                        platform = platform.toPlatformEntity(),
                    ),
                )
            }

        return entity.toDeviceToken()
    }

    @Transactional
    fun unregisterDevice(
        userId: UserId,
        token: String
    ) {
        val trimmedToken = token.trim()
        val userToken = deviceTokenRepository.findByToken(trimmedToken)
            ?: throw InvalidDeviceTokenException()

        if (userToken.userId != userId) {
            throw UnauthorizedException()
        }

        deviceTokenRepository.deleteByToken(trimmedToken)
    }

    fun sendNewTabEntryNotifications(
        recipientUserIds: List<UserId>,
        senderUserId: UserId,
        senderUsername: String,
        message: String,
        groupId: GroupId,
    ) {
        val deviceTokens = deviceTokenRepository.findByUserIdIn(recipientUserIds)
        if (deviceTokens.isEmpty()) {
            logger.info("No device tokens found for $recipientUserIds")
            return
        }

        val recipients = deviceTokens
            .filter { it.userId != senderUserId }
            .map { it.toDeviceToken() }
        if (recipients.isEmpty()) {
            logger.info("No device tokens found after removing sender")
            return
        }

        val notification = PushNotification(
            title = "New tab entry from $senderUsername",
            recipients = recipients,
            message = message,
            groupId = groupId,
            data = mapOf(
                "groupId" to groupId.toString(),
                "type" to "new_tab_entry",
            )
        )

        firebasePushNotificationService.sendNotification(notification)
    }
}
