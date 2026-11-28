package de.tabmates.server.notification.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.exception.UnauthorizedException
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.notification.domain.exception.InvalidDeviceTokenException
import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.domain.model.PushNotification
import de.tabmates.server.notification.infra.database.entities.DeviceTokenEntity
import de.tabmates.server.notification.infra.database.mappers.toDeviceToken
import de.tabmates.server.notification.infra.database.mappers.toPlatformEntity
import de.tabmates.server.notification.infra.database.repositories.DeviceTokenRepository
import de.tabmates.server.notification.infra.deeplink.DeepLinkBuilder
import de.tabmates.server.notification.infra.i18n.PushContentRenderer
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
    private val pushContentRenderer: PushContentRenderer,
    private val deepLinkBuilder: DeepLinkBuilder,
) {
    private val retryQueue = ConcurrentSkipListMap<Long, MutableList<RetryData>>()
    private val logger = LoggerFactory.getLogger(PushNotificationService::class.java)

    @Transactional
    fun registerDevice(
        userId: UserId,
        token: String?,
        fid: String? = null,
        platform: DeviceToken.Platform,
        locale: String,
    ): DeviceToken {
        val trimmedToken = token?.trim()?.takeIf { it.isNotEmpty() }
        val trimmedFid = fid?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedToken == null && trimmedFid == null) {
            throw InvalidDeviceTokenException()
        }

        // The FID identifies the installation, so it wins over the token: an installation that
        // registered by token before it learned its FID is upgraded in place, not duplicated.
        val byFid = trimmedFid?.let { deviceTokenRepository.findByFid(it) }
        val byToken = trimmedToken?.let { deviceTokenRepository.findByToken(it) }
        val existing = byFid ?: byToken

        if (existing == null && !firebasePushNotificationService.isValidTarget(trimmedToken, trimmedFid)) {
            throw InvalidDeviceTokenException()
        }

        // The token now belongs to the FID's row; drop the stale row holding it. Flush so the delete
        // reaches the database before the update would collide on the unique token index.
        if (byFid != null && byToken != null && byToken.id != byFid.id) {
            deviceTokenRepository.delete(byToken)
            deviceTokenRepository.flush()
        }

        // Upsert: clients re-register on login and on language change, so platform and locale
        // must be refreshed alongside the owner.
        val entity =
            if (existing != null) {
                deviceTokenRepository.save(
                    existing.apply {
                        this.userId = userId
                        this.platform = platform.toPlatformEntity()
                        this.locale = locale
                        // An FID registration states the installation's whole target: a client on
                        // the FID APIs no longer uses its token, so a missing one is cleared.
                        // A token-only registration comes from a pre-FID build and leaves fid alone.
                        if (trimmedFid != null) {
                            this.fid = trimmedFid
                            this.token = trimmedToken
                        }
                    },
                )
            } else {
                deviceTokenRepository.save(
                    DeviceTokenEntity(
                        userId = userId,
                        token = trimmedToken,
                        fid = trimmedFid,
                        platform = platform.toPlatformEntity(),
                        locale = locale,
                    ),
                )
            }

        return entity.toDeviceToken()
    }

    // target is the device's FID or its legacy token, whichever the client holds.
    @Transactional
    fun unregisterDevice(
        userId: UserId,
        target: String,
    ) {
        val trimmed = target.trim()
        val device =
            deviceTokenRepository.findByFid(trimmed)
                ?: deviceTokenRepository.findByToken(trimmed)
                ?: throw InvalidDeviceTokenException()

        if (device.userId != userId) {
            throw UnauthorizedException()
        }

        deviceTokenRepository.delete(device)
    }

    // Called when a user deletes their account: drop every push target they own so no
    // notifications are ever sent to a device tied to a removed identity.
    @Transactional
    fun deleteAllDevicesForUser(userId: UserId) {
        val deleted = deviceTokenRepository.deleteByUserId(userId)
        logger.info("Deleted $deleted device token(s) for removed user $userId")
    }

    fun sendTabGroupEventNotifications(event: TabGroupEvent) {
        val targets = (event.recipientUserIds - event.actorId).toList()
        if (targets.isEmpty()) {
            return
        }

        val deviceTokens = deviceTokenRepository.findByUserIdIn(targets).map { it.toDeviceToken() }
        if (deviceTokens.isEmpty()) {
            logger.info("No device tokens found for $targets")
            return
        }

        // One notification per locale group: content is rendered in the device's language,
        // but the retry unit stays a single PushNotification exactly as before.
        deviceTokens.groupBy { it.locale }.forEach { (locale, devices) ->
            val content = pushContentRenderer.render(event, PushContentRenderer.resolveLocale(locale))
            sendWithRetry(
                notification =
                    PushNotification(
                        title = content.title,
                        message = content.body,
                        recipients = devices,
                        groupId = event.groupId,
                        channelId = content.channelId,
                        data =
                            mapOf(
                                "deepLink" to deepLinkBuilder.groupDeepLink(event.groupId),
                                "groupId" to event.groupId.toString(),
                                "type" to content.type,
                            ),
                    ),
            )
        }
    }

    private fun sendWithRetry(
        notification: PushNotification,
        attempt: Int = 0,
    ) {
        val result = firebasePushNotificationService.sendNotification(notification)

        result.permanentFailures.forEach {
            deviceTokenRepository.deleteById(it.id)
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
