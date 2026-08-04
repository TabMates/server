package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface RegisteredUserRepository : JpaRepository<RegisteredUserEntity, UserId> {
    fun findByEmail(email: String): RegisteredUserEntity?

    /**
     * Inserts a registered user under an id that already exists, which is only ever the
     * anonymous-to-registered migration. `has_verified_email` is hardcoded true because the sole
     * caller is the redemption of an emailed link — the address is proven before this runs.
     *
     * Every NOT NULL column has to be listed here: this bypasses JPA, so the entity's Kotlin
     * defaults and `@CreationTimestamp`/`@UpdateTimestamp` do not apply.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO user_service.users_registered
                (id, email, username, hashed_password, has_verified_email,
                 created_at, updated_at, last_signed_in_at)
            VALUES
                (:id, :email, :username, :hashedPassword, true,
                 CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: UserId,
        @Param("email") email: String,
        @Param("username") username: String,
        @Param("hashedPassword") hashedPassword: String,
    )

    /**
     * Clearing `deletionWarningSentAt` here is what cancels a pending inactivity deletion: signing in
     * starts a fresh dormancy stretch, so a warning belonging to the previous one is void, not merely
     * ignored. Keeping it in this one statement means the hot sign-in path gains no extra write.
     */
    @Modifying
    @Query(
        "UPDATE RegisteredUserEntity u SET u.lastSignedInAt = :timestamp, u.deletionWarningSentAt = NULL " +
            "WHERE u.id = :userId",
    )
    fun touchLastSignedInAt(
        @Param("userId") userId: UserId,
        @Param("timestamp") timestamp: Instant,
    ): Int

    /**
     * Dormant long enough to warn, but not yet due for deletion, and not already warned this stretch.
     * Ordered oldest-first so a backlog drains in the order it aged.
     *
     * Unverified addresses are excluded: they are typically typos whose verification mail already
     * bounced, so warning them burns the shared daily quota on another silent bounce.
     * `EmailService` swallows send failures, so nothing downstream would notice.
     *
     * Returns ids, not entities — the caller re-reads inside its own transaction, because a user who
     * signs in while the batch drains must not be judged on the value this query saw.
     */
    @Query(
        "SELECT u.id FROM RegisteredUserEntity u " +
            "WHERE u.lastSignedInAt < :warnCutoff AND u.lastSignedInAt >= :deleteCutoff " +
            "AND u.deletionWarningSentAt IS NULL AND u.hasVerifiedEmail = true " +
            "ORDER BY u.lastSignedInAt ASC",
    )
    fun findInactivityWarningCandidates(
        @Param("warnCutoff") warnCutoff: Instant,
        @Param("deleteCutoff") deleteCutoff: Instant,
        pageable: Pageable,
    ): List<UserId>

    @Query(
        "SELECT u.id FROM RegisteredUserEntity u WHERE u.lastSignedInAt < :deleteCutoff " +
            "ORDER BY u.lastSignedInAt ASC",
    )
    fun findInactiveUserIds(
        @Param("deleteCutoff") deleteCutoff: Instant,
        pageable: Pageable,
    ): List<UserId>

    @Modifying
    @Query("UPDATE RegisteredUserEntity u SET u.deletionWarningSentAt = :sentAt WHERE u.id = :userId")
    fun markDeletionWarningSent(
        @Param("userId") userId: UserId,
        @Param("sentAt") sentAt: Instant,
    ): Int
}
