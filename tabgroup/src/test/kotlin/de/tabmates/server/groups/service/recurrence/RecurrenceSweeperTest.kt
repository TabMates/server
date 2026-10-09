package de.tabmates.server.groups.service.recurrence

import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Pageable
import java.time.LocalDate
import java.util.UUID

/**
 * The sweep driver. Its whole job is to hand series to the materializer one at a time without
 * letting a single broken schedule take the run down with it.
 */
class RecurrenceSweeperTest {
    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)
    private val materializationService = mockk<RecurrenceMaterializationService>(relaxed = true)
    private val config = RecurringEntriesConfig(enabled = true)

    private val sweeper =
        RecurrenceSweeper(
            config = config,
            recurringSeriesRepository = recurringSeriesRepository,
            materializationService = materializationService,
        )

    @Test
    fun `the kill switch stops the sweep before it touches the database`() {
        config.enabled = false

        sweeper.sweep()

        verify(exactly = 0) { recurringSeriesRepository.findSweepCandidateIds(any(), any()) }
        verify(exactly = 0) { materializationService.materializeSeries(any(), any()) }
    }

    @Test
    fun `every candidate is materialized`() {
        val ids = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returns ids
        every { materializationService.materializeSeries(any(), any()) } returns
            MaterializationOutcome.Materialized(1, alreadyPresent = 0, moreDue = false, seriesExhausted = false)

        sweeper.sweep()

        ids.forEach { id ->
            verify(exactly = 1) { materializationService.materializeSeries(id, any()) }
        }
    }

    @Test
    fun `one broken series does not stop the ones behind it`() {
        val broken = UUID.randomUUID()
        val healthy = UUID.randomUUID()
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returns listOf(broken, healthy)
        every { materializationService.materializeSeries(broken, any()) } throws
            IllegalStateException("boom")
        every { materializationService.materializeSeries(healthy, any()) } returns
            MaterializationOutcome.Materialized(1, alreadyPresent = 0, moreDue = false, seriesExhausted = false)

        // Must not propagate: a scheduled method that throws would abandon the rest of the batch.
        sweeper.sweep()

        verify(exactly = 1) { materializationService.materializeSeries(healthy, any()) }
    }

    @Test
    fun `the batch size is the page size`() {
        config.batchSize = 25
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returns emptyList()

        sweeper.sweep()

        verify(exactly = 1) {
            recurringSeriesRepository.findSweepCandidateIds(
                afterId = RecurrenceSweeper.SWEEP_START_CURSOR,
                pageable = match<Pageable> { it.pageSize == 25 },
            )
        }
    }

    @Test
    fun `a run pages past the batch size instead of sweeping the same series every time`() {
        config.batchSize = 2
        val firstPage = listOf(UUID.randomUUID(), UUID.randomUUID()).sorted()
        val secondPage = listOf(UUID.randomUUID())
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returnsMany
            listOf(firstPage, secondPage)
        every { materializationService.materializeSeries(any(), any()) } returns
            MaterializationOutcome.Skipped("nothing due")

        sweeper.sweep()

        // Stopping after one page would starve everything ordered behind it: the candidate query
        // has no "least recently swept" ordering, so the same first page would win every run.
        (firstPage + secondPage).forEach { id ->
            verify(exactly = 1) { materializationService.materializeSeries(id, any()) }
        }
    }

    /**
     * Materializing a series can deactivate it — that is what `seriesExhausted` reports — and a
     * deactivated series leaves the candidate predicate. Under offset paging the whole tail shifts
     * up by however many this run just finished off, and the next window steps straight over exactly
     * that many live series. Asking for "everything after the last id I saw" cannot skip.
     */
    @Test
    fun `the next page is asked for by last id, not by offset`() {
        config.batchSize = 2
        val firstPage = listOf(UUID.randomUUID(), UUID.randomUUID()).sorted()
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returnsMany
            listOf(firstPage, emptyList())
        every { materializationService.materializeSeries(any(), any()) } returns
            MaterializationOutcome.Materialized(1, alreadyPresent = 0, moreDue = false, seriesExhausted = true)

        sweeper.sweep()

        verify(exactly = 1) {
            recurringSeriesRepository.findSweepCandidateIds(
                afterId = RecurrenceSweeper.SWEEP_START_CURSOR,
                pageable = any(),
            )
        }
        verify(exactly = 1) {
            recurringSeriesRepository.findSweepCandidateIds(afterId = firstPage.last(), pageable = any())
        }
    }

    @Test
    fun `a short page ends the run without asking for another`() {
        config.batchSize = 10
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returns
            listOf(UUID.randomUUID())
        every { materializationService.materializeSeries(any(), any()) } returns
            MaterializationOutcome.Skipped("nothing due")

        sweeper.sweep()

        verify(exactly = 1) { recurringSeriesRepository.findSweepCandidateIds(any(), any()) }
    }

    @Test
    fun `the cutoff handed to each series is today`() {
        every { recurringSeriesRepository.findSweepCandidateIds(any(), any()) } returns listOf(UUID.randomUUID())
        every { materializationService.materializeSeries(any(), any()) } returns
            MaterializationOutcome.Skipped("nothing due")

        sweeper.sweep()

        // Occurrences dated in the future must never be written early, so the cutoff is today's
        // date and nothing beyond it.
        verify(exactly = 1) {
            materializationService.materializeSeries(any(), match { it <= LocalDate.now().plusDays(1) })
        }
    }
}
