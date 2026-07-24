package de.tabmates.server.user.service

import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.service.JwtService
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Optional
import java.util.UUID

/**
 * Refresh-token reuse detection (M2). Rotation deletes a token's stored hash the moment it's used,
 * so presenting a well-formed, unexpired refresh JWT whose hash is no longer stored means the token
 * was replayed — a theft signal. The response is to revoke every session for that user.
 */
class AuthServiceRefreshReuseTest {
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val anonymousUserRepository = mockk<AnonymousUserRepository>(relaxed = true)
    private val passwordEncoder = mockk<PasswordEncoder>(relaxed = true)
    private val jwtService = mockk<JwtService>(relaxed = true)
    private val refreshTokenRepository = mockk<RefreshTokenRepository>(relaxed = true)
    private val emailVerificationService = mockk<EmailVerificationService>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)

    private val service =
        AuthService(
            registeredUserRepository = registeredUserRepository,
            anonymousUserRepository = anonymousUserRepository,
            passwordEncoder = passwordEncoder,
            jwtService = jwtService,
            refreshTokenRepository = refreshTokenRepository,
            emailVerificationService = emailVerificationService,
            eventPublisher = eventPublisher,
        )

    private val userId = UUID.randomUUID()

    @Test
    fun `replaying a rotated refresh token revokes all sessions for the user`() {
        val token = "valid.but.rotated"
        every { jwtService.validateRefreshToken(token) } returns true
        every { jwtService.getUserIdFromToken(token) } returns userId
        every { registeredUserRepository.findById(userId) } returns
            Optional.of(
                RegisteredUserEntity(
                    id = userId,
                    email = "a@b.test",
                    username = "alice",
                    hashedPassword = "hashed",
                    hasVerifiedEmail = true,
                ),
            )
        // No stored row matches the presented (already-rotated) token.
        every { refreshTokenRepository.findByUserIdAndHashedToken(userId, any()) } returns null

        assertThrows<InvalidTokenException> { service.refresh(token) }

        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
    }
}
