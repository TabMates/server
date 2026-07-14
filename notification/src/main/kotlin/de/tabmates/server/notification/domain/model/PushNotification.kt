package de.tabmates.server.notification.domain.model

import de.tabmates.server.common.domain.type.GroupId
import java.util.UUID

data class PushNotification(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val recipients: List<DeviceToken>,
    val message: String,
    val groupId: GroupId,
    // Android notification channel id; null lets the app fall back to its default channel.
    val channelId: String? = null,
    val data: Map<String, String> = mapOf(),
)
