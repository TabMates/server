package de.tabmates.server.user.infra.database.entities

import de.tabmates.server.common.domain.type.UserId
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp
import java.time.Instant

@Entity
@Table(
    name = "users_registered",
    schema = "user_service",
    indexes = [
        Index(name = "idx_users_email", columnList = "email"),
        Index(name = "idx_users_registered_last_signed_in_at", columnList = "last_signed_in_at"),
    ],
)
class RegisteredUserEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UserId? = null,
    @Column(nullable = false, unique = true)
    var email: String,
    @Column
    var pendingEmail: String? = null,
    @Column(nullable = false)
    var username: String,
    @Column(nullable = false)
    var hashedPassword: String,
    @Column(nullable = false)
    var hasVerifiedEmail: Boolean = false,
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
    @UpdateTimestamp
    var updatedAt: Instant = Instant.now(),
    @Column(name = "last_signed_in_at", nullable = false)
    var lastSignedInAt: Instant = Instant.now(),
    /**
     * When the inactivity-deletion warning was sent for the *current* dormancy stretch. Only an
     * idempotency guard, so the warning isn't re-sent every day of the grace period — eligibility
     * itself is derived from [lastSignedInAt]. Cleared on sign-in, which starts a fresh stretch.
     */
    @Column(name = "deletion_warning_sent_at")
    var deletionWarningSentAt: Instant? = null,
)
