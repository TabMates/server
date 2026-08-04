package de.tabmates.server.user.service.retention

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.infra.database.entities.AnonymousUserEntity
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.service.UserProfileService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccountRetentionProcessorTest {
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val anonymousUserRepository = mockk<AnonymousUserRepository>(relaxed = true)
    private val userProfileService = mockk<UserProfileService>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val lockQuery = mockk<Query>(relaxed = true)
    private val entityManager =
        mockk<EntityManager> {
            every { createNativeQuery(any<String>()) } returns lockQuery
        }

    private val processor =
        AccountRetentionProcessor(
            registeredUserRepository = registeredUserRepository,
            anonymousUserRepository = anonymousUserRepository,
            userProfileService = userProfileService,
            eventPublisher = eventPublisher,
            entityManager = entityManager,
        )

    private val userId: UUID = UUID.randomUUID()
    private val lastSignedInAt: Instant = Instant.now().minus(701, ChronoUnit.DAYS)
    private val warnCutoff: Instant = Instant.now().minus(700, ChronoUnit.DAYS)
    private val deleteCutoff: Instant = Instant.now().minus(730, ChronoUnit.DAYS)
    private val thresholdDays = 730L

    init {
        // The lock is read off the end of a setParameter chain, so the stub has to return itself.
        every { lockQuery.setParameter(any<String>(), any()) } returns lockQuery
        every { anonymousUserRepository.findById(any()) } returns Optional.empty()
        every { registeredUserRepository.findById(any()) } returns Optional.empty()
    }

    private fun lockAcquired(acquired: Boolean) {
        every { lockQuery.singleResult } returns acquired
    }

    private fun dormantUser(
        signedInAt: Instant = lastSignedInAt,
        warnedAt: Instant? = null,
    ) = RegisteredUserEntity(
        id = userId,
        email = "dormant@example.com",
        username = "alice",
        hashedPassword = "hashed",
        hasVerifiedEmail = true,
        lastSignedInAt = signedInAt,
        deletionWarningSentAt = warnedAt,
    )

    private fun registeredRowIs(user: RegisteredUserEntity?) {
        every { registeredUserRepository.findById(userId) } returns Optional.ofNullable(user)
    }

    @Test
    fun `warnUser publishes the warning and records that it was sent`() {
        lockAcquired(true)
        registeredRowIs(dormantUser())
        every { eventPublisher.publish(any<UserEvent.InactivityWarning>()) } returns true

        assertTrue(processor.warnUser(userId, warnCutoff, thresholdDays))

        verify(exactly = 1) {
            eventPublisher.publish(
                UserEvent.InactivityWarning(
                    userId = userId,
                    email = "dormant@example.com",
                    username = "alice",
                    // Carried, not derived downstream: the thresholds are configurable, so the mail
                    // must state this account's real dates rather than restate the policy.
                    lastSignedInAt = lastSignedInAt,
                    scheduledDeletionAt = lastSignedInAt.plus(thresholdDays, ChronoUnit.DAYS),
                ),
            )
        }
        verify(exactly = 1) { registeredUserRepository.markDeletionWarningSent(userId = userId, sentAt = any()) }
    }

    @Test
    fun `warnUser skips a user who signed in after the candidate query`() {
        lockAcquired(true)
        // The candidate list was built before this sign-in; the re-read inside the lock catches it.
        registeredRowIs(dormantUser(signedInAt = Instant.now()))

        assertFalse(processor.warnUser(userId, warnCutoff, thresholdDays))

        verify(exactly = 0) { eventPublisher.publish(any()) }
        verify(exactly = 0) { registeredUserRepository.markDeletionWarningSent(any(), any()) }
    }

    @Test
    fun `warnUser does not warn twice in one dormancy stretch`() {
        lockAcquired(true)
        registeredRowIs(dormantUser(warnedAt = Instant.now().minus(2, ChronoUnit.DAYS)))

        assertFalse(processor.warnUser(userId, warnCutoff, thresholdDays))

        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `warnUser leaves the marker unset when the broker rejects the event`() {
        lockAcquired(true)
        registeredRowIs(dormantUser())
        every { eventPublisher.publish(any<UserEvent.InactivityWarning>()) } returns false

        assertFalse(processor.warnUser(userId, warnCutoff, thresholdDays))

        // Unset means the next sweep re-picks this user, who is still inside the warning window.
        verify(exactly = 0) { registeredUserRepository.markDeletionWarningSent(any(), any()) }
    }

    @Test
    fun `warnUser does nothing when another instance holds the lock`() {
        lockAcquired(false)
        registeredRowIs(dormantUser())

        assertFalse(processor.warnUser(userId, warnCutoff, thresholdDays))

        verify(exactly = 0) { eventPublisher.publish(any()) }
        verify(exactly = 0) { registeredUserRepository.markDeletionWarningSent(any(), any()) }
    }

    @Test
    fun `deleteAccount runs the shared cascade for a still-dormant registered user`() {
        lockAcquired(true)
        registeredRowIs(dormantUser(signedInAt = Instant.now().minus(800, ChronoUnit.DAYS)))

        assertTrue(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 1) { userProfileService.deleteInactiveAccount(userId) }
    }

    @Test
    fun `deleteAccount runs the shared cascade for a still-dormant guest`() {
        lockAcquired(true)
        every { anonymousUserRepository.findById(userId) } returns
            Optional.of(
                AnonymousUserEntity(
                    id = userId,
                    username = "ghost",
                    lastSignedInAt = Instant.now().minus(900, ChronoUnit.DAYS),
                ),
            )

        assertTrue(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 1) { userProfileService.deleteInactiveAccount(userId) }
    }

    @Test
    fun `deleteAccount spares a registered user who signed in after the candidate query`() {
        lockAcquired(true)
        registeredRowIs(dormantUser(signedInAt = Instant.now()))

        // The whole promise of the feature: signing in cancels the deletion on *this* sweep, not
        // merely the next one.
        assertFalse(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 0) { userProfileService.deleteInactiveAccount(any()) }
    }

    @Test
    fun `deleteAccount spares a guest who signed in after the candidate query`() {
        lockAcquired(true)
        every { anonymousUserRepository.findById(userId) } returns
            Optional.of(AnonymousUserEntity(id = userId, username = "ghost", lastSignedInAt = Instant.now()))

        assertFalse(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 0) { userProfileService.deleteInactiveAccount(any()) }
    }

    @Test
    fun `deleteAccount does nothing when the account is gone from both tables`() {
        lockAcquired(true)

        assertFalse(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 0) { userProfileService.deleteInactiveAccount(any()) }
    }

    @Test
    fun `deleteAccount does nothing when another instance holds the lock`() {
        lockAcquired(false)
        registeredRowIs(dormantUser(signedInAt = Instant.now().minus(800, ChronoUnit.DAYS)))

        assertFalse(processor.deleteAccount(userId, deleteCutoff))

        verify(exactly = 0) { userProfileService.deleteInactiveAccount(any()) }
    }

    @Test
    fun `deleteAccount reports a lost race instead of propagating`() {
        lockAcquired(true)
        registeredRowIs(dormantUser(signedInAt = Instant.now().minus(800, ChronoUnit.DAYS)))
        every { userProfileService.deleteInactiveAccount(userId) } throws UserNotFoundException()

        // The account is gone either way — the sweep must keep going, not abort the whole batch.
        assertFalse(processor.deleteAccount(userId, deleteCutoff))
    }

    @Test
    fun `the advisory lock is namespaced per user`() {
        lockAcquired(true)
        registeredRowIs(dormantUser())
        every { eventPublisher.publish(any<UserEvent.InactivityWarning>()) } returns true

        processor.warnUser(userId, warnCutoff, thresholdDays)

        // Two instances working on different accounts must not block each other.
        verify(exactly = 1) { lockQuery.setParameter("userKey", userId.hashCode()) }
    }
}
