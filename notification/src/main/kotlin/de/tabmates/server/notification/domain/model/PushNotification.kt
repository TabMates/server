package de.tabmates.server.notification.domain.model

import de.tabmates.server.common.domain.type.GroupId
import java.util.UUID

data class PushNotification(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val recipients: List<DeviceToken>,
    val message: String,
    val groupId: GroupId,
    val data: Map<String, String> = mapOf(),
)
