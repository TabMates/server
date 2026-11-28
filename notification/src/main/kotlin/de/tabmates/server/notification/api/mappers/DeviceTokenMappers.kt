package de.tabmates.server.notification.api.mappers

import de.tabmates.server.notification.api.dto.DeviceTokenDto
import de.tabmates.server.notification.api.dto.PlatformDto
import de.tabmates.server.notification.domain.model.DeviceToken

fun DeviceToken.toDeviceTokenDto(): DeviceTokenDto {
    return DeviceTokenDto(
        userId = userId,
        token = token,
        fid = fid,
        createdAt = createdAt,
    )
}

fun PlatformDto.toPlatform(): DeviceToken.Platform {
    return when (this) {
        PlatformDto.ANDROID -> DeviceToken.Platform.ANDROID
        PlatformDto.IOS -> DeviceToken.Platform.IOS
        PlatformDto.DESKTOP -> DeviceToken.Platform.DESKTOP
        PlatformDto.WEB -> DeviceToken.Platform.WEB
    }
}
