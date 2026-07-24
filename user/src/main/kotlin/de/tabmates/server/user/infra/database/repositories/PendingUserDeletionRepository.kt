package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.PendingUserDeletionEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

interface PendingUserDeletionRepository : JpaRepository<PendingUserDeletionEntity, UserId> {
    /** Markers still unpublished after the grace period — the sweep's re-publish candidates. */
    fun findByCreatedAtLessThan(cutoff: Instant): List<PendingUserDeletionEntity>
}
