package de.tabmates.server.groups.service.recurrence

import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Writes the entries every live recurring series owes, every couple of hours.
 *
 * The server generates occurrences rather than clients doing it on the way in, because a group's
 * balances are shared: if the ledger only advanced when somebody opened the app, everyone's numbers
 * would sit stale until the most active member happened to log in. Clients still render an
 * occurrence that is due but not yet written as a placeholder, which is what makes the gap between
 * a due date and the next sweep invisible — and what makes an offline device look correct too.
 *
 * Running more often than daily is not about the schedule needing it — a series produces at most one
 * occurrence a day — but about shrinking that gap, and about giving a large backlog several chances
 * to drain across a day instead of one.
 *
 * Deliberately not `@Transactional`: each series is its own transaction inside
 * [RecurrenceMaterializationService], so one broken schedule cannot roll back the entries written
 * for every group before it.
 */
@Component
class RecurrenceSweeper(
    private val config: RecurringEntriesConfig,
    private val recurringSeriesRepository: RecurringSeriesRepository,
    private val materializationService: RecurrenceMaterializationService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${tabmates.recurring-entries.sweep-cron:0 15 */2 * * *}")
    fun sweep() {
        if (!config.enabled) return

        // Pinned to UTC rather than the JVM default so the cutoff does not move when a host's
        // timezone does. Nothing in the schema records a per-user or per-group timezone, so one
        // shared cutoff is the only option available; the cost is that a member several zones away
        // may see an occurrence appear a few hours off their own midnight.
        val today = LocalDate.now(ZoneOffset.UTC)

        var seen = 0
        var materialized = 0
        var alreadyPresent = 0
        var parked = 0
        var backlogged = 0
        var cursor = SWEEP_START_CURSOR

        // Pages until the candidates run out, with no ceiling on the number of pages: taking only
        // the first would sweep the same series every run and starve everything ordered behind
        // them — the candidate query has no "least recently swept" ordering to rotate through, so
        // the fix is to visit them all. The loop still terminates on its own, because the cursor
        // only ever moves forward: the query asks for ids strictly above it.
        //
        // Paged by id rather than by offset, because materializing a series can deactivate it: it
        // then leaves the candidate set mid-run, everything behind it shifts up, and an offset
        // window skips exactly as many series as this run has just finished off.
        while (true) {
            val candidates =
                recurringSeriesRepository.findSweepCandidateIds(
                    afterId = cursor,
                    pageable = PageRequest.of(0, config.batchSize),
                )
            if (candidates.isEmpty()) break

            candidates.forEach { seriesId ->
                seen++
                // One broken series must not take the rest of the run down with it. Deliberately
                // Exception rather than runCatching, which would swallow Error too and leave the
                // sweep grinding through every remaining series after an OutOfMemoryError.
                val outcome =
                    try {
                        materializationService.materializeSeries(seriesId, today)
                    } catch (error: Exception) {
                        logger.error("Failed to materialize recurring series {}", seriesId, error)
                        return@forEach
                    }

                when (outcome) {
                    is MaterializationOutcome.Materialized -> {
                        materialized += outcome.count
                        alreadyPresent += outcome.alreadyPresent
                        if (outcome.moreDue) backlogged++
                    }

                    is MaterializationOutcome.Parked -> {
                        parked++
                    }

                    is MaterializationOutcome.Skipped -> {
                        // Nothing due, or another instance is already on this series.
                    }
                }
            }

            if (candidates.size < config.batchSize) break
            cursor = candidates.last()
        }

        if (seen > 0) {
            // "written" and "already present" are counted apart because a due slot can already hold
            // an entry; folding them together would report writes that never happened.
            logger.info(
                "Recurrence sweep: {} entr(ies) written, {} already present, from {} candidate " +
                    "series, {} parked, {} with a backlog",
                materialized,
                alreadyPresent,
                seen,
                parked,
                backlogged,
            )
        }
    }

    companion object {
        /**
         * Where a run's keyset cursor starts. All-zero, which sorts below every real id in Postgres'
         * bytewise uuid ordering, so the first page is effectively unbounded.
         */
        val SWEEP_START_CURSOR: RecurringSeriesId = UUID(0L, 0L)
    }
}
