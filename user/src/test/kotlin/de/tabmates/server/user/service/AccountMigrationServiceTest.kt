package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.infra.security.TokenGenerator
import de.tabmates.server.user.domain.exception.EmailVerificationTokenAlreadyUsedException
import de.tabmates.server.user.domain.exception.EmailVerificationTokenExpiredException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.domain.exception.UserNotAnonymousException
import de.tabmates.server.user.infra.database.entities.AnonymousUserEntity
import de.tabmates.server.user.infra.database.entities.PendingMigrationEntity
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.PendingMigrationRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AccountMigrationServiceTest {
    private val anonymousUserRepository = mockk<AnonymousUserRepository>(relaxed = true)
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val pendingMigrationRepository = mockk<PendingMigrationRepository>(relaxed = true)
    private val passwordEncoder = mockk<PasswordEncoder>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)

    private val service =
        AccountMigrationService(
            anonymousUserRepository = anonymousUserRepository,
            registeredUserRepository = registeredUserRepository,
            pendingMigrationRepository = pendingMigrationRepository,
            passwordEncoder = passwordEncoder,
            eventPublisher = eventPublisher,
            expiryHours = 24L,
        )

    private val userId: UserId = UUID.randomUUID()
    private val plaintextToken = "plaintext-token"

    init {
        every { pendingMigrationRepository.save(any()) } returnsArgument 0
        every { passwordEncoder.encode(any()) } returns "hashed-password"
        every { anonymousUserRepository.findById(userId) } returns Optional.of(anonymousUser())
        every { pendingMigrationRepository.findById(userId) } returns Optional.empty()
        every { registeredUserRepository.findByEmail(any()) } returns null
    }

    private fun anonymousUser() = AnonymousUserEntity(id = userId, username = "koala")

    private fun registeredUser(email: String) =
        RegisteredUserEntity(
            id = UUID.randomUUID(),
            email = email,
            username = "someone-else",
            hashedPassword = "other",
        )

    private fun pendingMigration(
        email: String = "new@example.com",
        usedAt: Instant? = null,
        expiresAt: Instant = Instant.now().plus(1, ChronoUnit.HOURS),
    ) = PendingMigrationEntity(
        userId = userId,
        email = email,
        hashedPassword = "hashed-password",
        hashedToken = TokenGenerator.hashToken(plaintextToken),
        expiresAt = expiresAt,
        usedAt = usedAt,
    )

    private fun givenPendingMigration(pendingMigration: PendingMigrationEntity?) {
        every {
            pendingMigrationRepository.findByHashedToken(TokenGenerator.hashToken(plaintextToken))
        } returns pendingMigration
    }

    // ---------------------------------------------------------------------------------------
    // requestMigration
    // ---------------------------------------------------------------------------------------

    @Test
    fun `requestMigration leaves the account completely untouched`() {
        service.requestMigration(userId, "new@example.com", "s3cret!")

        verify(exactly = 0) { anonymousUserRepository.deleteById(any()) }
        verify(exactly = 0) { anonymousUserRepository.delete(any()) }
        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
        verify(exactly = 0) { registeredUserRepository.save(any()) }
    }

    @Test
    fun `requestMigration stores the hashed password and a hashed token, never the plaintext`() {
        val stored = slot<PendingMigrationEntity>()
        every { pendingMigrationRepository.save(capture(stored)) } returnsArgument 0

        service.requestMigration(userId, "new@example.com", "s3cret!")

        assertEquals("hashed-password", stored.captured.hashedPassword)
        assertEquals(userId, stored.captured.userId)
        assertEquals("new@example.com", stored.captured.email)
        assertNull(stored.captured.usedAt)

        val publishedToken = publishedRequestEvent().verificationToken
        assertEquals(TokenGenerator.hashToken(publishedToken), stored.captured.hashedToken)
    }

    @Test
    fun `requestMigration mails the address it recorded`() {
        val pendingEmail = service.requestMigration(userId, "  new@example.com  ", "s3cret!")

        assertEquals("new@example.com", pendingEmail)
        val event = publishedRequestEvent()
        assertEquals("new@example.com", event.email)
        assertEquals("koala", event.username)
        assertEquals(userId, event.userId)
    }

    @Test
    fun `re-requesting replaces the previous request, invalidating the old link`() {
        val existing = pendingMigration(email = "typo@example.com")
        val supersededToken = existing.hashedToken
        every { pendingMigrationRepository.findById(userId) } returns Optional.of(existing)

        service.requestMigration(userId, "correct@example.com", "s3cret!")

        assertEquals("correct@example.com", existing.email)
        assertNotEquals(supersededToken, existing.hashedToken)
        verify(exactly = 1) { pendingMigrationRepository.save(existing) }
    }

    @Test
    fun `requestMigration refuses a caller who is not a guest`() {
        every { anonymousUserRepository.findById(userId) } returns Optional.empty()

        assertThrows<UserNotAnonymousException> {
            service.requestMigration(userId, "new@example.com", "s3cret!")
        }

        verify(exactly = 0) { pendingMigrationRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `requestMigration refuses an address that already has an account`() {
        every { registeredUserRepository.findByEmail("taken@example.com") } returns
            registeredUser("taken@example.com")

        assertThrows<UserAlreadyExistsException> {
            service.requestMigration(userId, "taken@example.com", "s3cret!")
        }

        verify(exactly = 0) { pendingMigrationRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    // ---------------------------------------------------------------------------------------
    // confirmMigration
    // ---------------------------------------------------------------------------------------

    @Test
    fun `confirmMigration migrates under the same id and keeps the sessions alive`() {
        val pending = pendingMigration()
        givenPendingMigration(pending)

        service.confirmMigration(plaintextToken)

        verify(exactly = 1) { anonymousUserRepository.deleteById(userId) }
        verify(exactly = 1) {
            registeredUserRepository.insertWithId(
                id = userId,
                email = "new@example.com",
                username = "koala",
                hashedPassword = "hashed-password",
            )
        }
        assertNotNull(pending.usedAt)
        verify(exactly = 1) {
            eventPublisher.publish(
                UserEvent.AnonymousToRegisteredMigrated(
                    userId = userId,
                    email = "new@example.com",
                    username = "koala",
                ),
            )
        }
    }

    @Test
    fun `confirmMigration rejects an unknown token`() {
        givenPendingMigration(null)

        assertThrows<InvalidTokenException> { service.confirmMigration(plaintextToken) }

        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
    }

    @Test
    fun `confirmMigration rejects an already used token`() {
        givenPendingMigration(pendingMigration(usedAt = Instant.now()))

        assertThrows<EmailVerificationTokenAlreadyUsedException> {
            service.confirmMigration(plaintextToken)
        }

        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
    }

    @Test
    fun `confirmMigration rejects an expired token`() {
        givenPendingMigration(
            pendingMigration(expiresAt = Instant.now().minus(1, ChronoUnit.HOURS)),
        )

        assertThrows<EmailVerificationTokenExpiredException> {
            service.confirmMigration(plaintextToken)
        }

        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
    }

    @Test
    fun `confirmMigration will not resurrect an account that was deleted meanwhile`() {
        givenPendingMigration(pendingMigration())
        every { anonymousUserRepository.findById(userId) } returns Optional.empty()

        assertThrows<InvalidTokenException> { service.confirmMigration(plaintextToken) }

        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
    }

    @Test
    fun `confirmMigration rejects an address claimed between request and redemption`() {
        val pending = pendingMigration()
        givenPendingMigration(pending)
        every { registeredUserRepository.findByEmail("new@example.com") } returns
            registeredUser("new@example.com")

        assertThrows<UserAlreadyExistsException> { service.confirmMigration(plaintextToken) }

        assertFalse(pending.isUsed)
        verify(exactly = 0) { anonymousUserRepository.deleteById(any()) }
        verify(exactly = 0) { registeredUserRepository.insertWithId(any(), any(), any(), any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    // ---------------------------------------------------------------------------------------
    // pendingEmailFor
    // ---------------------------------------------------------------------------------------

    @Test
    fun `pendingEmailFor reports a live request`() {
        every { pendingMigrationRepository.findById(userId) } returns
            Optional.of(pendingMigration())

        assertEquals("new@example.com", service.pendingEmailFor(userId))
    }

    @Test
    fun `pendingEmailFor ignores used and expired requests`() {
        every { pendingMigrationRepository.findById(userId) } returns
            Optional.of(pendingMigration(usedAt = Instant.now()))
        assertNull(service.pendingEmailFor(userId))

        every { pendingMigrationRepository.findById(userId) } returns
            Optional.of(pendingMigration(expiresAt = Instant.now().minus(1, ChronoUnit.HOURS)))
        assertNull(service.pendingEmailFor(userId))
    }

    @Test
    fun `pendingEmailFor reports nothing when there is no request`() {
        every { pendingMigrationRepository.findById(userId) } returns Optional.empty()

        assertNull(service.pendingEmailFor(userId))
    }

    // ---------------------------------------------------------------------------------------
    // deletePendingMigration / cleanup
    // ---------------------------------------------------------------------------------------

    @Test
    fun `deletePendingMigration drops the caller's request`() {
        service.deletePendingMigration(userId)

        verify(exactly = 1) { pendingMigrationRepository.deleteById(userId) }
    }

    @Test
    fun `deletePendingMigration goes through deleteById so a guest with no request is unaffected`() {
        service.deletePendingMigration(userId)

        // Account deletion calls this unconditionally, including for the guests who never asked to
        // migrate. deleteById is a silent no-op on a missing row; delete(entity) would need a
        // lookup first and a null-check, and getting that wrong would fail the whole delete.
        verify(exactly = 0) { pendingMigrationRepository.delete(any()) }
        verify(exactly = 0) { pendingMigrationRepository.deleteAll() }
    }

    @Test
    fun `the sweep deletes by expiry, not by age, and leaves live requests alone`() {
        val cutoff = slot<Instant>()
        every { pendingMigrationRepository.deleteByExpiresAtLessThan(capture(cutoff)) } returns Unit

        val before = Instant.now()
        service.cleanupExpiredPendingMigrations()
        val after = Instant.now()

        // Sweeping on created_at instead would delete live requests the moment they aged past the
        // window, cancelling migrations whose links are still valid.
        assertFalse(cutoff.captured.isBefore(before))
        assertFalse(cutoff.captured.isAfter(after))
    }

    private fun publishedRequestEvent(): UserEvent.RequestAnonymousMigration {
        val event = slot<UserEvent.RequestAnonymousMigration>()
        verify { eventPublisher.publish(capture(event)) }
        return event.captured
    }
}
