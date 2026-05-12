package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.AnonymousUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface AnonymousUserRepository : JpaRepository<AnonymousUserEntity, UserId> {
    @Modifying
    @Query("UPDATE AnonymousUserEntity u SET u.lastSignedInAt = :timestamp WHERE u.id = :userId")
    fun touchLastSignedInAt(
        @Param("userId") userId: UserId,
        @Param("timestamp") timestamp: Instant,
    ): Int
}
