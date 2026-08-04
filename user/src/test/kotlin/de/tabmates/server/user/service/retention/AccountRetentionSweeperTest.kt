package de.tabmates.server.user.service.retention

import de.tabmates.server.user.infra.config.AccountRetentionConfig
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccountRetentionSweeperTest {
    private val registeredUserRepository = mockk<RegisteredUserRepository>(relaxed = true)
    private val anonymousUserRepository = mockk<AnonymousUserRepository>(relaxed = true)
    private val processor = mockk<AccountRetentionProcessor>(relaxed = true)

    private fun sweeper(config: AccountRetentionConfig) =
        AccountRetentionSweeper(
            config = config,
            registeredUserRepository = registeredUserRepository,
            anonymousUserRepository = anonymousUserRepository,
            processor = processor,
        )

    private fun config(enabled: Boolean = true) =
        AccountRetentionConfig(
            enabled = enabled,
            inactivityThresholdDays = 730,
            warningLeadTimeDays = 30,
            warningBatchSize = 50,
            deletionBatchSize = 200,
        )

    @Test
    fun `sweep does nothing at all while the kill switch is off`() {
        sweeper(config(enabled = false)).sweep()

        verify(exactly = 0) { registeredUserRepository.findInactivityWarningCandidates(any(), any(), any()) }
        verify(exactly = 0) { registeredUserRepository.findInactiveUserIds(any(), any()) }
        verify(exactly = 0) { anonymousUserRepository.findInactiveUserIds(any(), any()) }
    }

    @Test
    fun `sweep derives the warning window from the threshold and the lead time`() {
        val warnCutoff = slot<Instant>()
        val deleteCutoff = slot<Instant>()
        every {
            registeredUserRepository.findInactivityWarningCandidates(
                capture(warnCutoff),
                capture(deleteCutoff),
                any(),
            )
        } returns emptyList()

        val now = Instant.now()
        sweeper(config()).sweep()

        // Warned at 700 days dormant, deleted at 730 — a 30-day grace period.
        assertCloseTo(now.minus(700, ChronoUnit.DAYS), warnCutoff.captured)
        assertCloseTo(now.minus(730, ChronoUnit.DAYS), deleteCutoff.captured)
    }

    @Test
    fun `sweep hands every candidate to the processor with the run's cutoffs`() {
        val warnId = UUID.randomUUID()
        val registeredId = UUID.randomUUID()
        val guestId = UUID.randomUUID()
        every {
            registeredUserRepository.findInactivityWarningCandidates(any(), any(), any())
        } returns listOf(warnId)
        every { registeredUserRepository.findInactiveUserIds(any(), any()) } returns listOf(registeredId)
        every { anonymousUserRepository.findInactiveUserIds(any(), any()) } returns listOf(guestId)

        sweeper(config()).sweep()

        // Ids, never entities: the processor re-reads inside its own lock so a sign-in mid-batch
        // is not judged on what the candidate query happened to see.
        verify(exactly = 1) { processor.warnUser(warnId, any(), 730L) }
        // Guests are never warned, but they are deleted on the same clock.
        verify(exactly = 1) { processor.deleteAccount(registeredId, any()) }
        verify(exactly = 1) { processor.deleteAccount(guestId, any()) }
    }

    @Test
    fun `sweep with the kill switch off never reaches the processor`() {
        every { registeredUserRepository.findInactivityWarningCandidates(any(), any(), any()) } returns
            listOf(UUID.randomUUID())
        every { registeredUserRepository.findInactiveUserIds(any(), any()) } returns listOf(UUID.randomUUID())
        every { anonymousUserRepository.findInactiveUserIds(any(), any()) } returns listOf(UUID.randomUUID())

        sweeper(config(enabled = false)).sweep()

        verify(exactly = 0) { processor.warnUser(any(), any(), any()) }
        verify(exactly = 0) { processor.deleteAccount(any(), any()) }
    }

    @Test
    fun `sweep caps each pass at its configured batch size`() {
        val warningPage = slot<Pageable>()
        val deletionPage = slot<Pageable>()
        every {
            registeredUserRepository.findInactivityWarningCandidates(any(), any(), capture(warningPage))
        } returns emptyList()
        every { registeredUserRepository.findInactiveUserIds(any(), capture(deletionPage)) } returns emptyList()

        sweeper(config()).sweep()

        assertEquals(PageRequest.of(0, 50), warningPage.captured)
        assertEquals(PageRequest.of(0, 200), deletionPage.captured)
    }

    @Test
    fun `one failing account does not abort the rest of the batch`() {
        val failing = UUID.randomUUID()
        val surviving = UUID.randomUUID()
        every { registeredUserRepository.findInactivityWarningCandidates(any(), any(), any()) } returns emptyList()
        every { registeredUserRepository.findInactiveUserIds(any(), any()) } returns listOf(failing, surviving)
        every { anonymousUserRepository.findInactiveUserIds(any(), any()) } returns emptyList()
        every { processor.deleteAccount(failing, any()) } throws IllegalStateException("cascade blew up")

        sweeper(config()).sweep()

        verify(exactly = 1) { processor.deleteAccount(surviving, any()) }
    }

    private fun assertCloseTo(
        expected: Instant,
        actual: Instant,
    ) {
        val drift = Duration.between(expected, actual).abs()
        assertTrue(drift < TOLERANCE, "expected $actual to be within $TOLERANCE of $expected (was off by $drift)")
    }

    companion object {
        private val TOLERANCE: Duration = Duration.ofSeconds(10)
    }
}
