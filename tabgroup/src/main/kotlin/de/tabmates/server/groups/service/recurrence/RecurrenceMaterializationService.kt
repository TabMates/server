package de.tabmates.server.groups.service.recurrence

import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.recurrence.ExchangeRateResolver
import de.tabmates.server.groups.domain.recurrence.RecurringOccurrenceGenerator
import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.mappers.toEntryType
import de.tabmates.server.groups.infra.database.mappers.toRecurrenceFrequency
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.service.TabEntryService
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate

/**
 * Turns one series' schedule into entries, as a single transaction.
 *
 * Split from [RecurrenceSweeper] on purpose rather than for tidiness: `@Transactional` only takes
 * effect through the Spring proxy, so a sweeper calling its own transactional method would silently
 * run every series in one transaction — or none — and a failure on the last series would roll back
 * every entry written before it.
 */
@Service
class RecurrenceMaterializationService(
    private val recurringSeriesRepository: RecurringSeriesRepository,
    private val recurringRuleRepository: RecurringRuleRepository,
    private val recurringExceptionRepository: RecurringExceptionRepository,
    private val groupRepository: GroupRepository,
    private val tabEntryService: TabEntryService,
    private val exchangeRateResolver: ExchangeRateResolver,
    private val entityManager: EntityManager,
    private val config: RecurringEntriesConfig,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * Writes everything [seriesId] owes up to [today], then advances its cursor.
     *
     * Both halves have to happen together, which is why they share one transaction: writing entries
     * without moving the cursor would produce them again on the next run, and the unique slot index
     * would be the only thing standing between that and a duplicated ledger.
     */
    @Transactional
    fun materializeSeries(
        seriesId: RecurringSeriesId,
        today: LocalDate,
    ): MaterializationOutcome {
        if (!tryLock(seriesId)) return MaterializationOutcome.Skipped("another run holds the lock")

        // Locked, not merely loaded: the advisory lock above keeps other sweeps off this series, but
        // a member editing the same schedule over REST is not holding it — see findByIdForUpdate.
        val series =
            recurringSeriesRepository.findByIdForUpdate(seriesId)
                ?: return MaterializationOutcome.Skipped("series no longer exists")
        if (!series.isActive) return MaterializationOutcome.Skipped("series is not active")
        if (series.needsAttention) return MaterializationOutcome.Skipped("series is parked")

        val rule =
            recurringRuleRepository.findLatestBySeriesId(seriesId)
                ?: return MaterializationOutcome.Skipped("series has no rule")
        val group =
            groupRepository.findByIdOrNull(series.groupId)
                ?: return MaterializationOutcome.Skipped("group no longer exists")

        val entryType = series.entryType.toEntryType()
        val currentMemberIds = group.participants.map { it.userId }.toSet()

        // Leaving a group never deletes data, so a template can end up naming someone who is no
        // longer a member. Writing that entry would break the same invariant every hand-created
        // entry is held to, so the series parks and waits for a human instead.
        val departed = departedParticipants(rule, entryType, currentMemberIds)
        if (departed.isNotEmpty()) {
            series.needsAttention = true
            series.updatedAt = Instant.now()
            logger.info(
                "Parking recurring series {}: {} participant(s) are no longer group members",
                seriesId,
                departed.size,
            )
            return MaterializationOutcome.Parked(departed)
        }

        val exceptionDates =
            recurringExceptionRepository
                .findAllBySeriesId(seriesId)
                .map { it.occurrenceDate }
                .toSet()

        val batch =
            RecurringOccurrenceGenerator.nextBatch(
                frequency = rule.freq.toRecurrenceFrequency(),
                interval = rule.intervalCount,
                anchorDate = rule.startDate,
                untilDate = rule.untilDate,
                occurrenceCount = rule.occurrenceCount,
                fromSlotIndex = rule.materializedSlotCount,
                asOf = today,
                exceptionDates = exceptionDates,
                maxOccurrences = config.capOccurrences,
                maxMonths = config.capMonths,
            )

        var created = 0
        batch.occurrenceDates.forEach { occurrenceDate ->
            val exchangeRate =
                exchangeRateResolver.resolve(
                    from = rule.currency,
                    to = group.defaultCurrency,
                    date = occurrenceDate,
                    fallback = rule.exchangeRate,
                )
            val write =
                tabEntryService.materializeOccurrence(
                    rule = rule,
                    entryType = entryType,
                    groupId = series.groupId,
                    occurrenceDate = occurrenceDate,
                    exchangeRate = exchangeRate,
                )
            if (write.created) created++
        }

        rule.materializedSlotCount = batch.nextSlotIndex
        if (batch.seriesExhausted) {
            series.isActive = false
        }
        series.updatedAt = Instant.now()

        return MaterializationOutcome.Materialized(
            count = created,
            alreadyPresent = batch.occurrenceDates.size - created,
            moreDue = batch.moreDue,
            seriesExhausted = batch.seriesExhausted,
        )
    }

    /**
     * Everyone the template pays, pays out to, or splits between who is no longer in the group.
     * Settlements have no splits, so only the two ends of the transfer are checked.
     */
    private fun departedParticipants(
        rule: RecurringRuleEntity,
        entryType: EntryType,
        currentMemberIds: Set<UserId>,
    ): Set<UserId> {
        val referenced =
            buildSet {
                add(rule.paidByUserId)
                if (entryType == EntryType.SETTLEMENT) {
                    rule.receivedByUserId?.let { add(it) }
                } else {
                    rule.templateSplits.forEach { add(it.participantId) }
                }
            }
        return referenced - currentMemberIds
    }

    /**
     * Non-blocking, transaction-scoped, and namespaced per series, so two instances only ever
     * contend over the same schedule. A loser skips and picks the series up on the next run — the
     * winner is mid-transaction and about to do exactly the work the loser would have done.
     */
    private fun tryLock(seriesId: RecurringSeriesId): Boolean =
        entityManager
            .createNativeQuery("SELECT pg_try_advisory_xact_lock(:namespace, :seriesKey)")
            .setParameter("namespace", RECURRENCE_LOCK_NAMESPACE)
            .setParameter("seriesKey", seriesId.hashCode())
            .singleResult as Boolean

    companion object {
        /**
         * Arbitrary but fixed, and deliberately adjacent to the account-retention namespace (4711)
         * so the two are easy to tell apart in `pg_locks`.
         */
        const val RECURRENCE_LOCK_NAMESPACE = 4712
    }
}

/** What one call to [RecurrenceMaterializationService.materializeSeries] did. */
sealed interface MaterializationOutcome {
    /** Nothing to do, or someone else is already doing it. [reason] is for logs only. */
    data class Skipped(val reason: String) : MaterializationOutcome

    /** The template names people who have left the group; a human has to repair it. */
    data class Parked(val departedParticipantIds: Set<UserId>) : MaterializationOutcome

    data class Materialized(
        /** Entries actually inserted. */
        val count: Int,
        /**
         * Due slots that already held an entry, so nothing was written for them: a soft-deleted
         * occurrence keeping its slot, or a client that promoted its placeholder before the sweep
         * arrived. Counted apart from [count] so the sweep's log states rows written, not slots seen.
         */
        val alreadyPresent: Int,
        /** Occurrences were held back by this run's caps; the next run continues from the cursor. */
        val moreDue: Boolean,
        /** The rule reached its own `until`/`count` limit and the series has been deactivated. */
        val seriesExhausted: Boolean,
    ) : MaterializationOutcome
}
