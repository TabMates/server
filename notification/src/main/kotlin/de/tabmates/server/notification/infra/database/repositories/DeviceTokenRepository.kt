package de.tabmates.server.notification.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.notification.infra.database.entities.DeviceTokenEntity
import org.springframework.data.jpa.repository.JpaRepository

interface DeviceTokenRepository : JpaRepository<DeviceTokenEntity, Long> {
    fun findByUserIdIn(userIds: List<UserId>): List<DeviceTokenEntity>

    fun findByToken(token: String): DeviceTokenEntity?

    fun findByFid(fid: String): DeviceTokenEntity?

    fun deleteByUserId(userId: UserId): Int
}
