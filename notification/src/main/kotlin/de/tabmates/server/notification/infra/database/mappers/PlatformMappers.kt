package de.tabmates.server.notification.infra.database.mappers

import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.infra.database.entities.PlatformEntity

fun DeviceToken.Platform.toPlatformEntity(): PlatformEntity {
    return when (this) {
        DeviceToken.Platform.ANDROID -> PlatformEntity.ANDROID
    }
}

fun PlatformEntity.toPlatform(): DeviceToken.Platform {
    return when (this) {
        PlatformEntity.ANDROID -> DeviceToken.Platform.ANDROID
    }
}
