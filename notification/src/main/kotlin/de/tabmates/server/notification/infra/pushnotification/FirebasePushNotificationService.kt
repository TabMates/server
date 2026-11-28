package de.tabmates.server.notification.infra.pushnotification

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.AndroidNotification
import com.google.firebase.messaging.ApnsConfig
import com.google.firebase.messaging.Aps
import com.google.firebase.messaging.BatchResponse
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.MessagingErrorCode
import com.google.firebase.messaging.Notification
import com.google.firebase.messaging.WebpushConfig
import com.google.firebase.messaging.WebpushFcmOptions
import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.domain.model.PushNotification
import de.tabmates.server.notification.domain.model.PushNotificationSendResult
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ResourceLoader
import org.springframework.stereotype.Service
import java.io.ByteArrayInputStream
import java.util.Base64

@Service
class FirebasePushNotificationService(
    @param:Value("\${firebase.credentials-path:}")
    private val credentialsPath: String,
    @param:Value("\${firebase.credentials-json:}")
    private val credentialsJson: String,
    private val resourceLoader: ResourceLoader,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @PostConstruct
    fun initialize() {
        try {
            val credentialsStream =
                if (credentialsJson.isNotBlank()) {
                    logger.info("Loading Firebase credentials from environment variable (Base64-encoded)")
                    ByteArrayInputStream(Base64.getDecoder().decode(credentialsJson.trim()))
                } else {
                    logger.info("Loading Firebase credentials from classpath: $credentialsPath")
                    resourceLoader.getResource(credentialsPath).inputStream
                }

            val options =
                FirebaseOptions
                    .builder()
                    .setCredentials(GoogleCredentials.fromStream(credentialsStream))
                    .build()

            FirebaseApp.initializeApp(options)
            logger.info("Firebase Admin SDK initialized successfully")
        } catch (e: Exception) {
            logger.error("Firebase Admin SDK failed to initialize", e)
            throw e
        }
    }

    // Dry-run send: FCM checks the target without delivering anything.
    fun isValidTarget(
        token: String?,
        fid: String?,
    ): Boolean {
        val message =
            Message
                .builder()
                .setTarget(token = token, fid = fid)
                .build()

        return try {
            FirebaseMessaging.getInstance().send(message, true)
            true
        } catch (e: FirebaseMessagingException) {
            logger.warn("Failed to validate Firebase device target", e)
            false
        }
    }

    fun sendNotification(notification: PushNotification): PushNotificationSendResult {
        val messages =
            notification.recipients.map { recipient ->
                Message
                    .builder()
                    .setTarget(token = recipient.token, fid = recipient.fid)
                    .setNotification(
                        Notification
                            .builder()
                            .setTitle(notification.title)
                            .setBody(notification.message)
                            .build(),
                    ).apply {
                        notification.data.forEach { (key, value) ->
                            putData(key, value)
                        }

                        when (recipient.platform) {
                            DeviceToken.Platform.ANDROID -> {
                                setAndroidConfig(
                                    AndroidConfig
                                        .builder()
                                        .setPriority(AndroidConfig.Priority.NORMAL)
                                        .setCollapseKey(notification.groupId.toString())
                                        .setRestrictedPackageName("de.tabmates.androidapp")
                                        .apply {
                                            notification.channelId?.let { channelId ->
                                                setNotification(
                                                    AndroidNotification
                                                        .builder()
                                                        .setChannelId(channelId)
                                                        .build(),
                                                )
                                            }
                                        }.build(),
                                )
                            }

                            DeviceToken.Platform.IOS -> {
                                setApnsConfig(
                                    ApnsConfig
                                        .builder()
                                        .setAps(Aps.builder().setSound("default").build())
                                        .build(),
                                )
                            }

                            DeviceToken.Platform.WEB -> {
                                notification.data["deepLink"]?.let { deepLink ->
                                    setWebpushConfig(
                                        WebpushConfig
                                            .builder()
                                            .setFcmOptions(WebpushFcmOptions.withLink(deepLink))
                                            .build(),
                                    )
                                }
                            }

                            // Desktop has no FCM client (it uses the /api/notifications/stream
                            // WebSocket instead); this branch exists only to keep the when exhaustive
                            // if a desktop token ever shows up.
                            DeviceToken.Platform.DESKTOP -> {
                                Unit
                            }
                        }
                    }.build()
            }

        return try {
            FirebaseMessaging.getInstance().sendEach(messages).toSendResult(notification.recipients)
        } catch (e: Exception) {
            // A total send failure (e.g. FCM unreachable) throws instead of reporting per-message
            // results. Treat every recipient as a temporary failure so the caller's retry queue
            // handles it, rather than letting the exception propagate and requeue the whole event.
            logger.warn("FCM sendEach failed for notification ${notification.id}; retrying all recipients", e)
            PushNotificationSendResult(
                succeeded = emptyList(),
                temporaryFailures = notification.recipients,
                permanentFailures = emptyList(),
            )
        }
    }

    // Prefer the FID. The token branch serves rows from builds released before FID support: remove
    // it, and drop the token column (see docs/migrations/V3__add_device_token_fid.md), once
    // min-supported excludes those builds and every device_tokens row has an fid.
    private fun Message.Builder.setTarget(
        token: String?,
        fid: String?,
    ): Message.Builder =
        when {
            fid != null -> {
                setFid(fid)
            }

            token != null -> {
                @Suppress("DEPRECATION")
                setToken(token)
            }

            else -> {
                error("Device has neither fid nor token")
            }
        }

    private fun BatchResponse.toSendResult(allDeviceTokens: List<DeviceToken>): PushNotificationSendResult {
        val succeeded = mutableListOf<DeviceToken>()
        val temporaryFailures = mutableListOf<DeviceToken>()
        val permanentFailures = mutableListOf<DeviceToken>()

        responses.forEachIndexed { index, sendResponse ->
            val deviceToken = allDeviceTokens[index]
            if (sendResponse.isSuccessful) {
                succeeded.add(deviceToken)
            } else {
                val errorCode = sendResponse.exception?.messagingErrorCode

                logger.warn("Failed to send push notification to device ${deviceToken.id}: $errorCode")

                when (errorCode) {
                    MessagingErrorCode.UNREGISTERED,
                    MessagingErrorCode.SENDER_ID_MISMATCH,
                    MessagingErrorCode.INVALID_ARGUMENT,
                    MessagingErrorCode.THIRD_PARTY_AUTH_ERROR,
                    -> {
                        permanentFailures.add(deviceToken)
                    }

                    MessagingErrorCode.INTERNAL,
                    MessagingErrorCode.QUOTA_EXCEEDED,
                    MessagingErrorCode.UNAVAILABLE,
                    null,
                    -> {
                        temporaryFailures.add(deviceToken)
                    }
                }
            }
        }

        logger.debug(
            "Push notifications sent. Succeeded: ${succeeded.size}, " +
                "Temporary Failures: ${temporaryFailures.size}, Permanent Failures: ${permanentFailures.size}",
        )

        return PushNotificationSendResult(
            succeeded = succeeded.toList(),
            temporaryFailures = temporaryFailures.toList(),
            permanentFailures = permanentFailures.toList(),
        )
    }
}
