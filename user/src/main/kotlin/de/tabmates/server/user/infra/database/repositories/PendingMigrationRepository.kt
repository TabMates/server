package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.PendingMigrationEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

interface PendingMigrationRepository : JpaRepository<PendingMigrationEntity, UserId> {
    fun findByHashedToken(hashedToken: String): PendingMigrationEntity?

    fun deleteByExpiresAtLessThan(now: Instant)
}
