package de.tabmates.server.notification.infra.database.mappers

import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.infra.database.entities.PlatformEntity

fun DeviceToken.Platform.toPlatformEntity(): PlatformEntity {
    return when (this) {
        DeviceToken.Platform.ANDROID -> PlatformEntity.ANDROID
        DeviceToken.Platform.IOS -> PlatformEntity.IOS
        DeviceToken.Platform.DESKTOP -> PlatformEntity.DESKTOP
        DeviceToken.Platform.WEB -> PlatformEntity.WEB
    }
}

fun PlatformEntity.toPlatform(): DeviceToken.Platform {
    return when (this) {
        PlatformEntity.ANDROID -> DeviceToken.Platform.ANDROID
        PlatformEntity.IOS -> DeviceToken.Platform.IOS
        PlatformEntity.DESKTOP -> DeviceToken.Platform.DESKTOP
        PlatformEntity.WEB -> DeviceToken.Platform.WEB
    }
}
