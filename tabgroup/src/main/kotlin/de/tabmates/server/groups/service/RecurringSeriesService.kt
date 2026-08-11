package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.event.RecurringSeriesChangedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidRecurringRuleException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.RecurringEntriesDisabledException
import de.tabmates.server.groups.domain.exception.RecurringSeriesNotFoundException
import de.tabmates.server.groups.domain.exception.TooManyActiveSeriesException
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.RecurringSeries
import de.tabmates.server.groups.domain.model.RecurringTemplate
import de.tabmates.server.groups.domain.recurrence.RecurringOccurrenceGenerator
import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.entities.RecurringExceptionEntity
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.RecurringSeriesEntity
import de.tabmates.server.groups.infra.database.mappers.toEntryTypeDatabase
import de.tabmates.server.groups.infra.database.mappers.toRecurrenceFrequency
import de.tabmates.server.groups.infra.database.mappers.toRecurrenceFrequencyDatabase
import de.tabmates.server.groups.infra.database.mappers.toRecurringSeries
import de.tabmates.server.groups.infra.database.mappers.toSplitType
import de.tabmates.server.groups.infra.database.mappers.toValue
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringTemplateSplitRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Creating, editing and ending recurring schedules.
 *
 * Deliberately separate from the machinery that runs them: this is the only place a member's
 * intent turns into stored state, and it reuses [TabEntryService]'s validators so a template is held
 * to exactly the standard a hand-created entry is, including the same rounding tolerance.
 */
@Service
class RecurringSeriesService(
    private val recurringSeriesRepository: RecurringSeriesRepository,
    private val recurringRuleRepository: RecurringRuleRepository,
    private val recurringTemplateSplitRepository: RecurringTemplateSplitRepository,
    private val recurringExceptionRepository: RecurringExceptionRepository,
    private val groupRepository: GroupRepository,
    private val groupParticipantRepository: GroupParticipantRepository,
    private val tabEntryRepository: TabEntryRepository,
    private val tabEntryService: TabEntryService,
    private val config: RecurringEntriesConfig,
    private val applicationEventPublisher: ApplicationEventPublisher,
) {
    @Transactional
    fun createSeries(
        groupId: GroupId,
        creatorId: UserId,
        template: RecurringTemplate,
        seriesId: RecurringSeriesId? = null,
    ): RecurringSeries {
        requireFeatureEnabled()

        // Idempotent create, matching the tab-entry write paths: a client retrying after a dropped
        // response must not end up with two schedules writing the same rent twice a month.
        if (seriesId != null) {
            recurringSeriesRepository.findByIdOrNull(seriesId)?.let { existing ->
                // A replay is still a request from someone, and the id came from the caller. Both
                // checks are needed before a word of the stored series goes back: membership of the
                // group being written to, and that the series is actually in it. Without them any
                // id handed to this endpoint returns that schedule's title, amounts and
                // participants to whoever asked, from any group on the server.
                requireMemberOfGroup(groupId, creatorId)
                if (existing.groupId != groupId) throw RecurringSeriesNotFoundException()

                // Announced again on purpose: the broadcast the original create sent is exactly what
                // a client retrying after a dropped response may have missed. The frame is the
                // canonical series, applied by id, so a member who already has it is unaffected.
                return existing
                    .toRecurringSeries(requireLatestRule(existing.id!!), skippedDatesOf(existing.id!!))
                    .also(::publishSeriesChanged)
            }
        }

        val group = requireMemberOfGroup(groupId, creatorId)
        val memberIds = group.participants.map { it.userId }.toSet()
        validateTemplate(template, memberIds)

        val activeSeries = recurringSeriesRepository.countByCreatedByUserIdAndIsActiveTrue(creatorId)
        if (activeSeries >= config.maxActiveSeriesPerUser) {
            throw TooManyActiveSeriesException(config.maxActiveSeriesPerUser)
        }

        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupNotFoundException()

        // Inserted rather than saved, because the id may be the caller's: see
        // RecurringSeriesRepository.insertWithId for what save does with a non-null generated id.
        // The entity below is built to hand to the mapper, never persisted — the insert is the
        // write — so both timestamps are passed in rather than defaulted on either side, leaving
        // the row and the response carrying the same instant.
        val newSeriesId = seriesId ?: UUID.randomUUID()
        val now = Instant.now()
        val series =
            RecurringSeriesEntity(
                id = newSeriesId,
                groupId = groupId,
                entryType = template.entryType.toEntryTypeDatabase(),
                createdByUserId = creatorId,
                createdBy = creator,
                createdAt = now,
                updatedAt = now,
            )
        recurringSeriesRepository.insertWithId(
            id = newSeriesId,
            groupId = groupId,
            entryType = series.entryType.name,
            createdByUserId = creatorId,
            createdAt = now,
            updatedAt = now,
        )
        insertRule(newSeriesId, sequenceNo = 0, template = template, createdByUserId = creatorId)

        // A series that did not exist a moment ago has nothing skipped; the replay path above is the
        // one that has to go and look.
        return series
            .toRecurringSeries(requireLatestRule(newSeriesId), skippedOccurrenceDates = emptyList())
            .also(::publishSeriesChanged)
    }

    /**
     * Applies [template] from [effectiveFrom] onwards, leaving everything before it alone.
     *
     * Implemented as a new revision rather than an edit in place: occurrences already written keep
     * the template they were built from, dates already skipped stay skipped, and the series id — the
     * thing every occurrence and skip points at — never moves.
     *
     * [effectiveFrom] has to be a date the current schedule would actually have produced. Allowing an
     * arbitrary date would silently re-anchor the rhythm, turning "the 1st of every month" into "the
     * 14th" because that happened to be the day someone opened the edit screen.
     */
    @Transactional
    fun updateThisAndFuture(
        seriesId: RecurringSeriesId,
        actorUserId: UserId,
        effectiveFrom: LocalDate,
        template: RecurringTemplate,
    ): RecurringSeries {
        requireFeatureEnabled()

        val series = requireSeriesForUpdate(seriesId)
        val group = requireMemberOfGroup(series.groupId, actorUserId)
        val currentRule = requireLatestRule(seriesId)

        if (template.entryType.toEntryTypeDatabase() != series.entryType) {
            throw InvalidRecurringRuleException(
                "a series' entry type is fixed; ${series.entryType} cannot become ${template.entryType}",
            )
        }
        if (!effectiveFrom.isAfter(today())) {
            throw InvalidRecurringRuleException("effectiveFrom must be a future date")
        }
        if (!isSlotDate(currentRule, effectiveFrom)) {
            throw InvalidRecurringRuleException(
                "effectiveFrom must be a date the current schedule produces",
            )
        }
        if (template.startDate != effectiveFrom) {
            throw InvalidRecurringRuleException("the new schedule must start on effectiveFrom")
        }

        validateTemplate(template, group.participants.map { it.userId }.toSet())

        // Closing a revision means giving it an end date, and `recurring_rules_end_check` allows a
        // rule only one kind of end. A count-bounded revision therefore has to give its count up as
        // it is closed, or the flush fails the constraint and the edit surfaces as a 500. Nothing is
        // lost: a superseded revision produces nothing, and the count it was carrying has already
        // been re-stated on the new revision by the caller.
        currentRule.untilDate = effectiveFrom.minusDays(1)
        currentRule.occurrenceCount = null
        insertRule(
            seriesId = seriesId,
            sequenceNo = currentRule.sequenceNo + 1,
            template = template,
            createdByUserId = actorUserId,
        )

        // A repaired template is what un-parks a series; there is nothing else that clears this.
        series.needsAttention = false
        series.isActive = true
        series.updatedAt = Instant.now()

        return series
            .toRecurringSeries(requireLatestRule(seriesId), skippedDatesOf(seriesId))
            .also(::publishSeriesChanged)
    }

    /** Skips one future occurrence. The slot is still consumed, so the series does not run longer. */
    @Transactional
    fun skipOccurrence(
        seriesId: RecurringSeriesId,
        occurrenceDate: LocalDate,
        actorUserId: UserId,
    ) {
        requireFeatureEnabled()

        val series = requireSeriesForUpdate(seriesId)
        requireMemberOfGroup(series.groupId, actorUserId)

        if (!occurrenceDate.isAfter(today())) {
            throw InvalidRecurringRuleException("only a future occurrence can be skipped")
        }
        if (tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) != null) {
            throw InvalidRecurringRuleException(
                "that occurrence already exists; delete the entry itself instead of skipping it",
            )
        }
        if (recurringExceptionRepository.existsBySeriesIdAndOccurrenceDate(seriesId, occurrenceDate)) {
            return
        }

        recurringExceptionRepository.save(
            RecurringExceptionEntity(
                seriesId = seriesId,
                occurrenceDate = occurrenceDate,
                createdByUserId = actorUserId,
            ),
        )
        series.updatedAt = Instant.now()

        // Read back rather than appended to a list in memory: the query flushes the insert above, so
        // the frame carries the same set the next sync would return.
        publishSeriesChanged(
            series.toRecurringSeries(requireLatestRule(seriesId), skippedDatesOf(seriesId)),
        )
    }

    @Transactional
    fun unskipOccurrence(
        seriesId: RecurringSeriesId,
        occurrenceDate: LocalDate,
        actorUserId: UserId,
    ) {
        requireFeatureEnabled()

        val series = requireSeriesForUpdate(seriesId)
        requireMemberOfGroup(series.groupId, actorUserId)

        if (recurringExceptionRepository.deleteBySeriesIdAndOccurrenceDate(seriesId, occurrenceDate) > 0) {
            series.updatedAt = Instant.now()
            publishSeriesChanged(
                series.toRecurringSeries(requireLatestRule(seriesId), skippedDatesOf(seriesId)),
            )
        }
    }

    /** Stops the schedule. Entries it already produced are ordinary entries and are left alone. */
    @Transactional
    fun endSeries(
        seriesId: RecurringSeriesId,
        actorUserId: UserId,
    ) {
        requireFeatureEnabled()

        val series = requireSeriesForUpdate(seriesId)
        requireMemberOfGroup(series.groupId, actorUserId)

        if (!series.isActive) return

        series.isActive = false
        series.updatedAt = Instant.now()

        publishSeriesChanged(
            series.toRecurringSeries(requireLatestRule(seriesId), skippedDatesOf(seriesId)),
        )
    }

    @Transactional(readOnly = true)
    fun getSeriesForGroup(
        groupId: GroupId,
        requestingUserId: UserId,
    ): List<RecurringSeries> {
        requireMemberOfGroup(groupId, requestingUserId)

        val seriesEntities = recurringSeriesRepository.findAllByGroupId(groupId)
        val seriesIds = seriesEntities.mapNotNull { it.id }.toSet()

        // One query each for the whole group's rules and skips rather than one per series,
        // mirroring SyncService. The newest revision is the only one a client renders, and it is
        // picked by sequence_no rather than by date because a "this and future" edit can start on
        // the same day the revision it replaces does.
        val latestRuleBySeries =
            recurringRuleRepository
                .findAllBySeriesIdIn(seriesIds)
                .groupBy { it.seriesId }
                .mapValues { (_, rules) -> rules.maxBy { it.sequenceNo } }

        val skipsBySeries =
            recurringExceptionRepository
                .findAllBySeriesIdIn(seriesIds)
                .groupBy { it.seriesId }
                .mapValues { (_, exceptions) -> exceptions.map { it.occurrenceDate }.sorted() }

        return seriesEntities.mapNotNull { series ->
            latestRuleBySeries[series.id]?.let {
                series.toRecurringSeries(it, skipsBySeries[series.id].orEmpty())
            }
        }
    }

    /**
     * Every date this series has had skipped, ascending — the set the wire carries.
     *
     * Past dates are deliberately not filtered out: a skipped slot is still consumed, so dropping
     * them would leave a client unable to tell an old skip from a slot that never had one, and its
     * arithmetic for a `COUNT` series would run the schedule past its real end.
     */
    private fun skippedDatesOf(seriesId: RecurringSeriesId): List<LocalDate> =
        recurringExceptionRepository
            .findAllBySeriesId(seriesId)
            .map { it.occurrenceDate }
            .sorted()

    /**
     * Tells open group screens that a schedule changed.
     *
     * In-process only, and deliberately not an `EventPublisher.publish`: the same reasoning that
     * keeps generated entries off the broker applies here. Editing a schedule should update a screen
     * someone is looking at, not push a notification to everyone in the group.
     *
     * Takes the fully built series so the listener, which runs after this transaction commits, never
     * touches a lazy association or the database.
     */
    private fun publishSeriesChanged(series: RecurringSeries) {
        applicationEventPublisher.publishEvent(RecurringSeriesChangedEvent(series.groupId, series))
    }

    private fun insertRule(
        seriesId: RecurringSeriesId,
        sequenceNo: Int,
        template: RecurringTemplate,
        createdByUserId: UserId,
    ) {
        val ruleId = UUID.randomUUID()
        recurringRuleRepository.insertWithId(
            id = ruleId,
            seriesId = seriesId,
            sequenceNo = sequenceNo,
            title = template.title,
            description = template.description,
            amount = template.amount,
            currency = template.currency.currencyCode,
            exchangeRate = template.exchangeRate,
            paidByUserId = template.paidByUserId,
            receivedByUserId = template.receivedByUserId,
            freq = template.frequency.toRecurrenceFrequencyDatabase().name,
            intervalCount = template.interval,
            startDate = template.startDate,
            untilDate = template.untilDate,
            occurrenceCount = template.occurrenceCount,
            createdByUserId = createdByUserId,
        )
        template.splits.forEach { split ->
            recurringTemplateSplitRepository.insertWithId(
                id = UUID.randomUUID(),
                ruleId = ruleId,
                participantId = split.participantId,
                splitType = split.split.toSplitType().name,
                value = split.split.toValue(),
                resolvedAmount = split.resolvedAmount,
            )
        }
    }

    private fun validateTemplate(
        template: RecurringTemplate,
        memberIds: Set<UserId>,
    ) {
        if (template.interval <= 0) {
            throw InvalidRecurringRuleException("interval must be greater than zero")
        }
        if (template.untilDate != null && template.occurrenceCount != null) {
            throw InvalidRecurringRuleException(
                "a schedule ends on a date or after a number of occurrences, not both",
            )
        }
        if (template.occurrenceCount != null && template.occurrenceCount <= 0) {
            throw InvalidRecurringRuleException("occurrenceCount must be greater than zero")
        }
        if (template.untilDate != null && template.untilDate.isBefore(template.startDate)) {
            throw InvalidRecurringRuleException("untilDate must not be before startDate")
        }

        // No backfill: a new schedule may not reach into the past and invent entries nobody agreed
        // to. One day of slack absorbs a member whose local date is ahead of the server's, since
        // nothing in the schema records anyone's timezone.
        if (template.startDate.isBefore(today().minusDays(1))) {
            throw InvalidRecurringRuleException("startDate must not be in the past")
        }

        asRuleViolation { tabEntryService.validateEntryText(template.title, template.description) }

        if (template.paidByUserId !in memberIds) {
            throw InvalidRecurringRuleException("paidByUserId must be a member of the group")
        }

        if (template.entryType == EntryType.SETTLEMENT) {
            val receivedByUserId =
                template.receivedByUserId
                    ?: throw InvalidRecurringRuleException("SETTLEMENT requires receivedByUserId")
            if (receivedByUserId !in memberIds) {
                throw InvalidRecurringRuleException("receivedByUserId must be a member of the group")
            }
            if (receivedByUserId == template.paidByUserId) {
                throw InvalidRecurringRuleException(
                    "SETTLEMENT paidByUserId and receivedByUserId must be different",
                )
            }
            if (template.splits.isNotEmpty()) {
                throw InvalidRecurringRuleException("SETTLEMENT must not have splits")
            }
            if (template.amount.signum() <= 0) {
                throw InvalidRecurringRuleException("SETTLEMENT amount must be greater than zero")
            }
        } else {
            if (template.receivedByUserId != null) {
                throw InvalidRecurringRuleException(
                    "${template.entryType} must not have receivedByUserId",
                )
            }
            if (template.splits.isEmpty()) {
                throw InvalidRecurringRuleException("${template.entryType} must have non-empty splits")
            }
            template.splits.forEach { split ->
                if (split.participantId !in memberIds) {
                    throw InvalidRecurringRuleException("split participant must be a member of the group")
                }
            }
            // Same check, same tolerance, same wording as a one-off entry gets.
            asRuleViolation {
                tabEntryService.validateSplitAmounts(template.entryType, template.amount, template.splits)
            }
        }
    }

    /**
     * Restates a shared validator's complaint as a rule violation.
     *
     * The rules are worth sharing with the one-off entry paths; the error code is not. A caller
     * posting a bad schedule should be told `INVALID_RECURRING_RULE`, not handed an error naming a
     * tab entry it never tried to create.
     */
    private inline fun <T> asRuleViolation(block: () -> T): T =
        try {
            block()
        } catch (error: InvalidTabEntryException) {
            throw InvalidRecurringRuleException(error.message ?: "invalid recurring template", error)
        }

    /**
     * Whether [date] is one of the dates [rule] produces.
     *
     * Walks slots rather than solving for an index, because monthly and yearly schedules clamp to
     * short months and have no closed form. Bounded so a far-future date cannot spin.
     */
    private fun isSlotDate(
        rule: RecurringRuleEntity,
        date: LocalDate,
    ): Boolean {
        val frequency = rule.freq.toRecurrenceFrequency()
        var slotIndex = rule.materializedSlotCount
        var steps = 0
        while (steps < MAX_SLOT_SCAN) {
            if (rule.occurrenceCount != null && slotIndex >= rule.occurrenceCount!!) return false
            val slotDate =
                RecurringOccurrenceGenerator.occurrenceDateForSlot(
                    frequency = frequency,
                    interval = rule.intervalCount,
                    anchorDate = rule.startDate,
                    slotIndex = slotIndex,
                )
            if (slotDate == date) return rule.untilDate == null || !slotDate.isAfter(rule.untilDate!!)
            if (slotDate > date) return false
            slotIndex++
            steps++
        }
        return false
    }

    private fun requireFeatureEnabled() {
        if (!config.enabled) throw RecurringEntriesDisabledException()
    }

    /**
     * Every method below the create path is read-then-write on a series with no `@Version`, so the
     * row is locked before anything is checked — see [RecurringSeriesRepository.findByIdForUpdate].
     */
    private fun requireSeriesForUpdate(seriesId: RecurringSeriesId): RecurringSeriesEntity =
        recurringSeriesRepository.findByIdForUpdate(seriesId)
            ?: throw RecurringSeriesNotFoundException()

    private fun requireLatestRule(seriesId: RecurringSeriesId): RecurringRuleEntity =
        recurringRuleRepository.findLatestBySeriesId(seriesId)
            ?: throw RecurringSeriesNotFoundException("Recurring series $seriesId has no rule")

    private fun requireMemberOfGroup(
        groupId: GroupId,
        userId: UserId,
    ) = groupRepository.findGroupById(groupId, userId) ?: throw GroupNotFoundException()

    /**
     * Pinned to UTC, like the sweep's cutoff, so both ends of the feature agree on what "today"
     * means regardless of where a host or a member happens to be.
     */
    private fun today(): LocalDate = LocalDate.now(ZoneOffset.UTC)

    private companion object {
        /** Slots walked looking for an edit boundary before giving up. Years of daily occurrences. */
        const val MAX_SLOT_SCAN = 10_000
    }
}
