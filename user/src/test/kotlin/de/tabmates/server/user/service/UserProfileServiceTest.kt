package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.domain.exception.EmailNotVerifiedException
import de.tabmates.server.user.domain.exception.InvalidCredentialsException
import de.tabmates.server.user.domain.exception.SameEmailException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.domain.model.EmailVerificationToken
import de.tabmates.server.user.domain.model.User
import de.tabmates.server.user.domain.model.UserType
import de.tabmates.server.user.infra.database.entities.AnonymousUserEntity
import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenPurpose
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.EmailVerificationTokenRepository
import de.tabmates.server.user.infra.database.repositories.PasswordResetTokenRepository
import de.tabmates.server.user.infra.database.repositories.PendingUserDeletionRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import de.tabmates.server.user.service.deletion.UserDeletionCommittedEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.time.Instant
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UserProfileServiceTest {
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val anonymousUserRepository = mockk<AnonymousUserRepository>(relaxed = true)
    private val refreshTokenRepository = mockk<RefreshTokenRepository>(relaxed = true)
    private val emailVerificationTokenRepository = mockk<EmailVerificationTokenRepository>(relaxed = true)
    private val passwordResetTokenRepository = mockk<PasswordResetTokenRepository>(relaxed = true)
    private val emailVerificationService = mockk<EmailVerificationService>(relaxed = true)
    private val accountMigrationService = mockk<AccountMigrationService>(relaxed = true)
    private val passwordEncoder = mockk<PasswordEncoder>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val pendingUserDeletionRepository = mockk<PendingUserDeletionRepository>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)

    private val service =
        UserProfileService(
            registeredUserRepository = registeredUserRepository,
            anonymousUserRepository = anonymousUserRepository,
            refreshTokenRepository = refreshTokenRepository,
            emailVerificationTokenRepository = emailVerificationTokenRepository,
            passwordResetTokenRepository = passwordResetTokenRepository,
            pendingUserDeletionRepository = pendingUserDeletionRepository,
            emailVerificationService = emailVerificationService,
            accountMigrationService = accountMigrationService,
            passwordEncoder = passwordEncoder,
            eventPublisher = eventPublisher,
            applicationEventPublisher = applicationEventPublisher,
        )

    private val userId = UUID.randomUUID()

    init {
        every { registeredUserRepository.save(any()) } returnsArgument 0
        every { pendingUserDeletionRepository.save(any()) } returnsArgument 0
    }

    private fun registeredUser(hasVerifiedEmail: Boolean = true) =
        RegisteredUserEntity(
            id = userId,
            email = "old@example.com",
            username = "alice",
            hashedPassword = "hashed",
            hasVerifiedEmail = hasVerifiedEmail,
        )

    private fun verificationToken(user: RegisteredUserEntity) =
        EmailVerificationToken(
            id = 1L,
            token = "plaintext-token",
            hashedToken = "hashed-token",
            user =
                User(
                    id = user.id!!,
                    username = user.username,
                    email = user.email,
                    hasVerifiedEmail = user.hasVerifiedEmail,
                    userType = UserType.REGISTERED,
                    lastSignedInAt = Instant.now(),
                ),
        )

    @Test
    fun `changeEmail throws when user does not exist`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> {
            service.changeEmail(userId = userId, newEmail = "new@example.com", password = "pw")
        }
    }

    @Test
    fun `changeEmail rejects wrong password without saving or publishing`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("wrong", "hashed") } returns false

        assertThrows<InvalidCredentialsException> {
            service.changeEmail(userId = userId, newEmail = "new@example.com", password = "wrong")
        }

        verify(exactly = 0) { registeredUserRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `changeEmail rejects users without a verified email`() {
        val user = registeredUser(hasVerifiedEmail = false)
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("pw", "hashed") } returns true

        assertThrows<EmailNotVerifiedException> {
            service.changeEmail(userId = userId, newEmail = "new@example.com", password = "pw")
        }
    }

    @Test
    fun `changeEmail rejects the current email as new email`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("pw", "hashed") } returns true

        assertThrows<SameEmailException> {
            service.changeEmail(userId = userId, newEmail = " old@example.com ", password = "pw")
        }
    }

    @Test
    fun `changeEmail rejects an email already taken by another account`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("pw", "hashed") } returns true
        every { registeredUserRepository.findByEmail("new@example.com") } returns
            RegisteredUserEntity(
                id = UUID.randomUUID(),
                email = "new@example.com",
                username = "bob",
                hashedPassword = "other",
            )

        assertThrows<UserAlreadyExistsException> {
            service.changeEmail(userId = userId, newEmail = "new@example.com", password = "pw")
        }

        verify(exactly = 0) { registeredUserRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `changeEmail stores pending email, creates change token and publishes event`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("pw", "hashed") } returns true
        every { registeredUserRepository.findByEmail("new@example.com") } returns null
        every {
            emailVerificationService.createVerificationToken(
                userEntity = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = "new@example.com",
            )
        } returns verificationToken(user)

        service.changeEmail(userId = userId, newEmail = " new@example.com ", password = "pw")

        assertEquals("new@example.com", user.pendingEmail)
        assertEquals("old@example.com", user.email)
        verify(exactly = 1) { registeredUserRepository.save(user) }
        verify(exactly = 1) {
            emailVerificationService.createVerificationToken(
                userEntity = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = "new@example.com",
            )
        }
        verify(exactly = 1) {
            eventPublisher.publish(
                UserEvent.RequestEmailChange(
                    userId = userId,
                    newEmail = "new@example.com",
                    username = "alice",
                    verificationToken = "plaintext-token",
                ),
            )
        }
    }

    @Test
    fun `deleteAccount removes a registered user, their tokens and enqueues the cascade`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("pw", "hashed") } returns true

        service.deleteAccount(userId = userId, password = "pw")

        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
        verify(exactly = 1) { emailVerificationTokenRepository.deleteByUser(user) }
        verify(exactly = 1) { passwordResetTokenRepository.deleteByUser(user) }
        verify(exactly = 1) { registeredUserRepository.delete(user) }
        // The cascade is not published inline any more: a durability marker is written in-tx and the
        // AMQP publish is deferred to AFTER_COMMIT via the in-process event.
        verify(exactly = 1) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 1) {
            applicationEventPublisher.publishEvent(
                UserDeletionCommittedEvent(userId = userId, username = "alice"),
            )
        }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `deleteAccount rejects a registered user with wrong password without deleting or enqueuing`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)
        every { passwordEncoder.matches("wrong", "hashed") } returns false

        assertThrows<InvalidCredentialsException> {
            service.deleteAccount(userId = userId, password = "wrong")
        }

        verify(exactly = 0) { registeredUserRepository.delete(any()) }
        verify(exactly = 0) { refreshTokenRepository.deleteByUserId(any()) }
        verify(exactly = 0) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any()) }
    }

    @Test
    fun `deleteAccount rejects a registered user when no password is supplied`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)

        assertThrows<InvalidCredentialsException> {
            service.deleteAccount(userId = userId, password = null)
        }

        verify(exactly = 0) { registeredUserRepository.delete(any()) }
        verify(exactly = 0) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any()) }
    }

    @Test
    fun `deleteAccount removes an anonymous user without a password and enqueues the cascade`() {
        val anonymousUser = AnonymousUserEntity(id = userId, username = "ghost")
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns Optional.of(anonymousUser)

        service.deleteAccount(userId = userId, password = null)

        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
        // Without this, a migration link still in the inbox would re-create the deleted account.
        verify(exactly = 1) { accountMigrationService.deletePendingMigration(userId) }
        verify(exactly = 1) { anonymousUserRepository.delete(anonymousUser) }
        verify(exactly = 0) { emailVerificationTokenRepository.deleteByUser(any()) }
        verify(exactly = 0) { passwordResetTokenRepository.deleteByUser(any()) }
        verify(exactly = 1) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 1) {
            applicationEventPublisher.publishEvent(
                UserDeletionCommittedEvent(userId = userId, username = "ghost"),
            )
        }
    }

    @Test
    fun `getUserWithPendingEmail reports a registered user's outstanding email change`() {
        val user = registeredUser().apply { pendingEmail = "new@example.com" }
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)

        val result = service.getUserWithPendingEmail(userId)

        assertEquals(userId, result.user.id)
        assertEquals("old@example.com", result.user.email)
        assertEquals("new@example.com", result.pendingEmail)
        assertEquals(UserType.REGISTERED, result.user.userType)
        verify(exactly = 0) { accountMigrationService.pendingEmailFor(any()) }
    }

    @Test
    fun `getUserWithPendingEmail reports a guest's outstanding migration`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns
            Optional.of(AnonymousUserEntity(id = userId, username = "ghost"))
        every { accountMigrationService.pendingEmailFor(userId) } returns "new@example.com"

        val result = service.getUserWithPendingEmail(userId)

        assertEquals(UserType.ANONYMOUS, result.user.userType)
        assertNull(result.user.email)
        assertEquals("new@example.com", result.pendingEmail)
    }

    @Test
    fun `getUserWithPendingEmail reports no pending email when nothing is outstanding`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns
            Optional.of(AnonymousUserEntity(id = userId, username = "ghost"))
        every { accountMigrationService.pendingEmailFor(userId) } returns null

        assertNull(service.getUserWithPendingEmail(userId).pendingEmail)
    }

    @Test
    fun `getUserWithPendingEmail throws when the user exists in neither table`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> { service.getUserWithPendingEmail(userId) }
    }

    @Test
    fun `deleteInactiveAccount removes a registered user without checking a password`() {
        val user = registeredUser()
        every { registeredUserRepository.findById(userId) } returns Optional.of(user)

        service.deleteInactiveAccount(userId)

        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
        verify(exactly = 1) { emailVerificationTokenRepository.deleteByUser(user) }
        verify(exactly = 1) { passwordResetTokenRepository.deleteByUser(user) }
        verify(exactly = 1) { registeredUserRepository.delete(user) }
        verify(exactly = 1) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 1) {
            applicationEventPublisher.publishEvent(
                UserDeletionCommittedEvent(userId = userId, username = "alice"),
            )
        }
        // The system path has no session to prove a password against; it must never consult one.
        verify(exactly = 0) { passwordEncoder.matches(any(), any()) }
    }

    @Test
    fun `deleteInactiveAccount removes an anonymous user and enqueues the cascade`() {
        val anonymousUser = AnonymousUserEntity(id = userId, username = "ghost")
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns Optional.of(anonymousUser)

        service.deleteInactiveAccount(userId)

        verify(exactly = 1) { refreshTokenRepository.deleteByUserId(userId) }
        verify(exactly = 1) { accountMigrationService.deletePendingMigration(userId) }
        verify(exactly = 1) { anonymousUserRepository.delete(anonymousUser) }
        verify(exactly = 1) {
            applicationEventPublisher.publishEvent(
                UserDeletionCommittedEvent(userId = userId, username = "ghost"),
            )
        }
        verify(exactly = 0) { passwordEncoder.matches(any(), any()) }
    }

    @Test
    fun `deleteInactiveAccount throws when the account is already gone`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns Optional.empty()

        // AccountRetentionProcessor relies on this to detect a lost race rather than double-deleting.
        assertThrows<UserNotFoundException> { service.deleteInactiveAccount(userId) }

        verify(exactly = 0) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any()) }
    }

    @Test
    fun `deleteAccount throws when the user exists in neither table`() {
        every { registeredUserRepository.findById(userId) } returns Optional.empty()
        every { anonymousUserRepository.findById(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> {
            service.deleteAccount(userId = userId, password = null)
        }

        verify(exactly = 0) { pendingUserDeletionRepository.save(any()) }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any()) }
    }
}
