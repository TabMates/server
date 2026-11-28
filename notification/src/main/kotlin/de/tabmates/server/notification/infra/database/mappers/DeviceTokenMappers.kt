package de.tabmates.server.notification.infra.database.mappers

import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.infra.database.entities.DeviceTokenEntity

fun DeviceTokenEntity.toDeviceToken(): DeviceToken {
    return DeviceToken(
        id = this.id,
        userId = this.userId,
        token = this.token,
        fid = this.fid,
        platform = this.platform.toPlatform(),
        locale = this.locale,
        createdAt = this.createdAt,
    )
}
