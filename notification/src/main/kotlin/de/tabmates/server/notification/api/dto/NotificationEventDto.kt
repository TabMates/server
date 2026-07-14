package de.tabmates.server.notification.api.dto

/**
 * A notification frame pushed over the `/api/notifications/stream` WebSocket.
 * Cross-repo contract: must match the app's `NotificationEventDto`
 * (TabMatesApp features/notifications/data/…/dto/NotificationEventDto.kt),
 * used by platforms without FCM (Desktop/Web) to render a local notification.
 */
data class NotificationEventDto(
    val title: String,
    val body: String,
    val deepLink: String? = null,
)
