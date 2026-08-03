package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.infra.security.TokenGenerator
import de.tabmates.server.user.domain.exception.EmailVerificationTokenAlreadyUsedException
import de.tabmates.server.user.domain.exception.EmailVerificationTokenExpiredException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenEntity
import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenPurpose
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.repositories.EmailVerificationTokenRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailVerificationServiceTest {
    private val emailVerificationTokenRepository = mockk<EmailVerificationTokenRepository>(relaxed = true)
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val refreshTokenRepository = mockk<RefreshTokenRepository>(relaxed = true)
    private val accountMigrationService = mockk<AccountMigrationService>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)

    private val service =
        EmailVerificationService(
            emailVerificationTokenRepository = emailVerificationTokenRepository,
            registeredUserRepository = registeredUserRepository,
            refreshTokenRepository = refreshTokenRepository,
            accountMigrationService = accountMigrationService,
            eventPublisher = eventPublisher,
            expiryHours = 24L,
        )

    private val userId = UUID.randomUUID()
    private val plaintextToken = "plaintext-token"

    init {
        every { emailVerificationTokenRepository.save(any()) } returnsArgument 0
        every { registeredUserRepository.save(any()) } returnsArgument 0
    }

    private fun user(hasVerifiedEmail: Boolean = false) =
        RegisteredUserEntity(
            id = userId,
            email = "old@example.com",
            username = "alice",
            hashedPassword = "hashed",
            hasVerifiedEmail = hasVerifiedEmail,
        )

    private fun tokenEntity(
        user: RegisteredUserEntity,
        purpose: EmailVerificationTokenPurpose = EmailVerificationTokenPurpose.ACCOUNT_VERIFICATION,
        pendingEmail: String? = null,
        usedAt: Instant? = null,
        expiresAt: Instant = Instant.now().plus(1, ChronoUnit.HOURS),
    ) = EmailVerificationTokenEntity(
        id = 1L,
        hashedToken = TokenGenerator.hashToken(plaintextToken),
        expiresAt = expiresAt,
        user = user,
        purpose = purpose,
        pendingEmail = pendingEmail,
        usedAt = usedAt,
    )

    private fun givenToken(token: EmailVerificationTokenEntity) {
        every {
            emailVerificationTokenRepository.findByHashedToken(TokenGenerator.hashToken(plaintextToken))
        } returns token
    }

    @Test
    fun `verifyEmail offers a token it does not own to the migration service`() {
        every { emailVerificationTokenRepository.findByHashedToken(any()) } returns null

        service.verifyEmail(plaintextToken)

        verify(exactly = 1) { accountMigrationService.confirmMigration(plaintextToken) }
    }

    @Test
    fun `verifyEmail rejects a token neither it nor the migration service knows`() {
        every { emailVerificationTokenRepository.findByHashedToken(any()) } returns null
        every { accountMigrationService.confirmMigration(any()) } throws InvalidTokenException("nope")

        assertThrows<InvalidTokenException> { service.verifyEmail(plaintextToken) }
    }

    @Test
    fun `a token this service owns never reaches the migration service`() {
        givenToken(tokenEntity(user()))

        service.verifyEmail(plaintextToken)

        verify(exactly = 0) { accountMigrationService.confirmMigration(any()) }
    }

    @Test
    fun `verifyEmail rejects an already used token`() {
        givenToken(tokenEntity(user(), usedAt = Instant.now()))

        assertThrows<EmailVerificationTokenAlreadyUsedException> { service.verifyEmail(plaintextToken) }
    }

    @Test
    fun `verifyEmail rejects an expired token`() {
        givenToken(tokenEntity(user(), expiresAt = Instant.now().minus(1, ChronoUnit.HOURS)))

        assertThrows<EmailVerificationTokenExpiredException> { service.verifyEmail(plaintextToken) }
    }

    @Test
    fun `account verification token marks the email as verified and publishes Verified`() {
        val user = user(hasVerifiedEmail = false)
        val token = tokenEntity(user)
        givenToken(token)

        service.verifyEmail(plaintextToken)

        assertTrue(user.hasVerifiedEmail)
        assertNotNull(token.usedAt)
        verify(exactly = 1) { registeredUserRepository.save(user) }
        verify(exactly = 1) {
            eventPublisher.publish(
                UserEvent.Verified(
                    userId = userId,
                    email = "old@example.com",
                    username = "alice",
                ),
            )
        }
        verify(exactly = 0) { refreshTokenRepository.deleteByUserId(any()) }
    }

    @Test
    fun `email change token swaps the email, kills sessions and publishes EmailUpdated`() {
        val user = user(hasVerifiedEmail = true).apply { pendingEmail = "new@example.com" }
        val token =
            tokenEntity(
                user = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = "new@example.com",
            )
        givenToken(token)
        every { registeredUserRepository.findByEmail("new@example.com") } returns null

        service.verifyEmail(plaintextToken)

        assertEquals("new@example.com", user.email)
        assertNull(user.pendingEmail)
        assertNotNull(token.usedAt)
        verify(exactly = 1) { registeredUserRepository.save(user) }
        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
        verify(exactly = 1) {
            eventPublisher.publish(
                UserEvent.EmailUpdated(
                    userId = userId,
                    oldEmail = "old@example.com",
                    newEmail = "new@example.com",
                    username = "alice",
                ),
            )
        }
    }

    @Test
    fun `email change token is rejected when the new email was taken in the meantime`() {
        val user = user(hasVerifiedEmail = true).apply { pendingEmail = "new@example.com" }
        val token =
            tokenEntity(
                user = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = "new@example.com",
            )
        givenToken(token)
        every { registeredUserRepository.findByEmail("new@example.com") } returns
            RegisteredUserEntity(
                id = UUID.randomUUID(),
                email = "new@example.com",
                username = "bob",
                hashedPassword = "other",
            )

        assertThrows<UserAlreadyExistsException> { service.verifyEmail(plaintextToken) }

        assertEquals("old@example.com", user.email)
        assertFalse(token.isUsed)
        verify(exactly = 0) { registeredUserRepository.save(any()) }
        verify(exactly = 0) { refreshTokenRepository.deleteByUserId(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `email change token without a pending email is invalid`() {
        val user = user(hasVerifiedEmail = true)
        givenToken(
            tokenEntity(
                user = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = null,
            ),
        )

        assertThrows<InvalidTokenException> { service.verifyEmail(plaintextToken) }
    }
}
