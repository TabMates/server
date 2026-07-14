package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenEntity
import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenPurpose
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant

interface EmailVerificationTokenRepository : JpaRepository<EmailVerificationTokenEntity, Long> {
    fun findByHashedToken(hashedToken: String): EmailVerificationTokenEntity?

    fun deleteByExpiresAtLessThan(now: Instant)

    @Modifying
    @Query("DELETE FROM EmailVerificationTokenEntity e WHERE e.user = :user")
    fun deleteByUser(user: RegisteredUserEntity)

    @Modifying
    @Query(
        """
        UPDATE EmailVerificationTokenEntity e
        SET e.usedAt = CURRENT_TIMESTAMP
        WHERE e.user = :user AND e.purpose = :purpose AND e.usedAt IS NULL
    """,
    )
    fun invalidateActiveTokensForUser(
        user: RegisteredUserEntity,
        purpose: EmailVerificationTokenPurpose,
    )
}
