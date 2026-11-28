package de.tabmates.server.notification.domain.model

import de.tabmates.server.common.domain.type.UserId
import java.time.Instant

data class DeviceToken(
    val id: Long,
    val userId: UserId,
    val token: String?,
    val fid: String? = null,
    val platform: Platform,
    val locale: String = "en",
    val createdAt: Instant = Instant.now(),
) {
    enum class Platform {
        ANDROID,
        IOS,
        DESKTOP,
        WEB,
    }
}
