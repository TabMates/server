package de.tabmates.server.user.infra.database.repositories

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface RegisteredUserRepository : JpaRepository<RegisteredUserEntity, UserId> {
    fun findByEmail(email: String): RegisteredUserEntity?

    @Modifying
    @Query(
        value = """
            INSERT INTO user_service.users_registered
                (id, email, username, hashed_password, has_verified_email, created_at, updated_at)
            VALUES
                (:id, :email, :username, :hashedPassword, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: UserId,
        @Param("email") email: String,
        @Param("username") username: String,
        @Param("hashedPassword") hashedPassword: String,
    )
}
