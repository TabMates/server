package de.tabmates.server.user.infra.database.entities

import de.tabmates.server.common.domain.type.UserId
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import java.time.Instant

/**
 * A guest's outstanding request to become a registered account. The migration itself happens only
 * when [hashedToken] is redeemed, so nothing here has touched the account yet — an address the user
 * cannot read costs them a re-submit rather than the account.
 *
 * [userId] is the id, so a re-request replaces the row and kills the previously mailed link. It
 * points at `users_anonymous` and carries no foreign key, because it has to outlive the moment that
 * row is deleted and re-inserted into `users_registered` under the same id.
 */
@Entity
@Table(
    name = "pending_migrations",
    schema = "user_service",
    indexes = [
        Index(name = "idx_pending_migrations_token", columnList = "hashed_token"),
        Index(name = "idx_pending_migrations_expires_at", columnList = "expires_at"),
    ],
)
class PendingMigrationEntity(
    @Id
    var userId: UserId,
    @Column(nullable = false)
    var email: String,
    @Column(nullable = false)
    var hashedPassword: String,
    @Column(nullable = false, unique = true)
    var hashedToken: String,
    @Column(nullable = false)
    var expiresAt: Instant,
    @Column
    var usedAt: Instant? = null,
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
) {
    val isUsed: Boolean
        get() = usedAt != null

    val isExpired: Boolean
        get() = Instant.now().isAfter(expiresAt)
}
