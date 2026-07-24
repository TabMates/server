package de.tabmates.server.user.infra.database.entities

import de.tabmates.server.common.domain.type.UserId
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import java.time.Instant

/**
 * Durability marker written in the same transaction that deletes a user. It exists only while the
 * [de.tabmates.server.common.domain.events.user.UserEvent.Deleted] cascade event is still
 * unconfirmed; once the broker confirms the publish the row is deleted. The account-deletion sweep
 * re-publishes any row that outlives the grace period, so a lost publish cannot silently orphan
 * cross-module PII.
 */
@Entity
@Table(name = "pending_user_deletions", schema = "user_service")
class PendingUserDeletionEntity(
    @Id
    var userId: UserId,
    @Column(nullable = false)
    var username: String,
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
)
