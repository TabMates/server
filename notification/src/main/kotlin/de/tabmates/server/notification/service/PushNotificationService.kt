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
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentSkipListMap

@Service
class PushNotificationService(
    private val deviceTokenRepository: DeviceTokenRepository,
    private val firebasePushNotificationService: FirebasePushNotificationService,
) {
    private val retryQueue = ConcurrentSkipListMap<Long, MutableList<RetryData>>()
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
        token: String,
    ) {
        val trimmedToken = token.trim()
        val userToken =
            deviceTokenRepository.findByToken(trimmedToken)
                ?: throw InvalidDeviceTokenException()

        if (userToken.userId != userId) {
            throw UnauthorizedException()
        }

        deviceTokenRepository.deleteByToken(trimmedToken)
    }

    fun sendNewTabEntryNotifications(
        recipientUserIds: List<UserId>,
        creatorUserId: UserId,
        creatorUsername: String,
        groupId: GroupId,
    ) {
        val deviceTokens = deviceTokenRepository.findByUserIdIn(recipientUserIds)
        if (deviceTokens.isEmpty()) {
            logger.info("No device tokens found for $recipientUserIds")
            return
        }

        val recipients =
            deviceTokens
                .filter { it.userId != creatorUserId }
                .map { it.toDeviceToken() }
        if (recipients.isEmpty()) {
            logger.info("No device tokens found after removing sender")
            return
        }

        val notification =
            PushNotification(
                title = "New tab entry from $creatorUsername",
                recipients = recipients,
                message = "$creatorUsername added a new tab entry to the group",
                groupId = groupId,
                data =
                    mapOf(
                        "groupId" to groupId.toString(),
                        "type" to "new_tab_entry",
                    ),
            )

        sendWithRetry(notification = notification)
    }

    private fun sendWithRetry(
        notification: PushNotification,
        attempt: Int = 0,
    ) {
        val result = firebasePushNotificationService.sendNotification(notification)

        result.permanentFailures.forEach {
            deviceTokenRepository.deleteByToken(it.token)
        }

        if (result.temporaryFailures.isNotEmpty() && attempt < RETRY_DELAYS_SECONDS.size) {
            val retryNotification =
                notification.copy(
                    recipients = result.temporaryFailures,
                )
            scheduleRetry(retryNotification, attempt + 1)
        }

        if (result.succeeded.isNotEmpty()) {
            logger.info("Successfully sent notification to ${result.succeeded.size} devices on attempt $attempt")
        }
    }

    private fun scheduleRetry(
        notification: PushNotification,
        attempt: Int,
    ) {
        // Use attempt - 1 because attempt starts at 1 for the first retry, but we want to use index 0 for the first delay
        val delay = RETRY_DELAYS_SECONDS.getOrElse(attempt - 1) { RETRY_DELAYS_SECONDS.last() }
        val executeAt = Instant.now().plusSeconds(delay)
        val executeAtMillis = executeAt.toEpochMilli()

        val retryData =
            RetryData(
                notification = notification,
                attempt = attempt,
                createdAt = Instant.now(),
            )

        retryQueue.compute(executeAtMillis) { _, retries ->
            (retries ?: mutableListOf()).apply { add(retryData) }
        }

        logger.info("Scheduled retry $attempt for ${notification.id} in $delay seconds")
    }

    @Scheduled(fixedDelay = SCHEDULED_RETRY_PERIOD)
    fun processRetries() {
        val now = Instant.now()
        val toProcess = retryQueue.headMap(now.toEpochMilli(), true)

        if (toProcess.isEmpty()) {
            return
        }

        val entries = toProcess.entries.toList()
        entries.forEach { (timeMillis, retries) ->
            retryQueue.remove(timeMillis)
            retries.forEach { entry ->
                try {
                    val age = Duration.between(entry.createdAt, now)
                    if (age.toMinutes() > MAX_RETRY_AGE_MINUTES) {
                        logger.warn("Dropping old retry ${age.toMinutes()} minutes old")
                        return@forEach
                    }

                    sendWithRetry(
                        notification = entry.notification,
                        attempt = entry.attempt,
                    )
                } catch (e: Exception) {
                    logger.warn(
                        "Error processing retry for notification ${entry.notification.id} on attempt ${entry.attempt}",
                        e,
                    )
                }
            }
        }
    }

    private data class RetryData(
        val notification: PushNotification,
        val attempt: Int,
        val createdAt: Instant,
    )

    companion object {
        private val RETRY_DELAYS_SECONDS =
            listOf(
                30L,
                60L,
                120L,
                300L,
                600L,
            )
        private const val MAX_RETRY_AGE_MINUTES = 30L
        private const val SCHEDULED_RETRY_PERIOD = 15_000L // 15 seconds
    }
}
