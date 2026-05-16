package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface GroupParticipantRepository : JpaRepository<GroupParticipantEntity, UserId> {
    fun findByUserIdIn(userIds: Set<UserId>): Set<GroupParticipantEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM GroupParticipantEntity p WHERE p.userId = :userId")
    fun findByUserIdForUpdate(userId: UserId): GroupParticipantEntity?
}
