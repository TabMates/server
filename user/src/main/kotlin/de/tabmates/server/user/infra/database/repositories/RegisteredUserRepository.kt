package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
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

    @Modifying
    @Query("UPDATE RegisteredUserEntity u SET u.lastSignedInAt = :timestamp WHERE u.id = :userId")
    fun touchLastSignedInAt(
        @Param("userId") userId: UserId,
        @Param("timestamp") timestamp: Instant,
    ): Int
}
