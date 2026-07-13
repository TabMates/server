package de.tabmates.server.user.infra.database.entities

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import java.time.Instant

enum class EmailVerificationTokenPurpose {
    ACCOUNT_VERIFICATION,
    EMAIL_CHANGE,
}

@Entity
@Table(
    name = "email_verification_tokens",
    schema = "user_service",
    indexes = [
        Index(name = "idx_email_verification_token_token", columnList = "hashed_token"),
    ],
)
class EmailVerificationTokenEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0,
    @Column(nullable = false, unique = true)
    var hashedToken: String,
    @Column(nullable = false)
    var expiresAt: Instant,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    var user: RegisteredUserEntity,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var purpose: EmailVerificationTokenPurpose = EmailVerificationTokenPurpose.ACCOUNT_VERIFICATION,
    @Column
    var pendingEmail: String? = null,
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
