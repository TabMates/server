package de.tabmates.server.notification.api.dto

import de.tabmates.server.common.domain.type.UserId
import java.time.Instant

data class DeviceTokenDto(
    val userId: UserId,
    val token: String?,
    val fid: String?,
    val createdAt: Instant,
)
