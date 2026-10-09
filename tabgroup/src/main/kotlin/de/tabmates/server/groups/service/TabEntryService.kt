package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.TabEntryDeletedEvent
import de.tabmates.server.groups.domain.event.TabEntryMaterializedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
import de.tabmates.server.groups.domain.model.ChangeType
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.TabEntryHistory
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryHistoryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.ChangeTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.SplitType
import de.tabmates.server.groups.infra.database.mappers.toChangeTypeDatabase
import de.tabmates.server.groups.infra.database.mappers.toEntryType
import de.tabmates.server.groups.infra.database.mappers.toEntryTypeDatabase
import de.tabmates.server.groups.infra.database.mappers.toGroupParticipant
import de.tabmates.server.groups.infra.database.mappers.toSplit
import de.tabmates.server.groups.infra.database.mappers.toSplitType
import de.tabmates.server.groups.infra.database.mappers.toTabEntry
import de.tabmates.server.groups.infra.database.mappers.toTabEntryHistory
import de.tabmates.server.groups.infra.database.mappers.toValue
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import de.tabmates.server.groups.infra.snapshot.SplitsSnapshotCodec
import de.tabmates.server.groups.infra.snapshot.toSplitsSnapshotJson
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.UUID

@Service
class TabEntryService(
    private val groupRepository: GroupRepository,
    private val groupParticipantRepository: GroupParticipantRepository,
    private val tabEntryRepository: TabEntryRepository,
    private val tabEntryHistoryRepository: TabEntryHistoryRepository,
    private val applicationEventPublisher: ApplicationEventPublisher,
    private val eventPublisher: EventPublisher,
    private val tabEntrySplitRepository: TabEntrySplitRepository,
    private val groupActivityService: GroupActivityService,
    private val recurringSeriesRepository: RecurringSeriesRepository,
) {
    companion object {
        // Match the backing column widths: TabEntryEntity.title is an implicit 255-char varchar,
        // description is length = 256.
        private const val MAX_TITLE_LENGTH = 255
        private const val MAX_DESCRIPTION_LENGTH = 256

        // Splits are stored at scale 4; a one-cent tolerance absorbs legitimate rounding when an
        // amount doesn't divide evenly, without leaving room for meaningful balance manipulation.
        private val SPLIT_SUM_TOLERANCE = BigDecimal("0.01")
    }

    @Transactional
    fun addExpense(
        groupId: GroupId,
        creatorId: UserId,
        paidByUserId: UserId,
        title: String,
        description: String,
        amount: BigDecimal,
        currency: Currency,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate,
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId? = null,
        recurringSeriesId: RecurringSeriesId? = null,
        recurringOccurrenceDate: LocalDate? = null,
    ): TabEntry =
        addSplitEntry(
            EntryType.EXPENSE,
            groupId,
            creatorId,
            paidByUserId,
            title,
            description,
            amount,
            currency,
            exchangeRate,
            entryDate,
            splits,
            tabEntryId,
            recurringSeriesId,
            recurringOccurrenceDate,
        )

    @Transactional
    fun addIncome(
        groupId: GroupId,
        creatorId: UserId,
        paidByUserId: UserId,
        title: String,
        description: String,
        amount: BigDecimal,
        currency: Currency,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate,
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId? = null,
        recurringSeriesId: RecurringSeriesId? = null,
        recurringOccurrenceDate: LocalDate? = null,
    ): TabEntry =
        addSplitEntry(
            EntryType.INCOME,
            groupId,
            creatorId,
            paidByUserId,
            title,
            description,
            amount,
            currency,
            exchangeRate,
            entryDate,
            splits,
            tabEntryId,
            recurringSeriesId,
            recurringOccurrenceDate,
        )

    @Transactional
    fun addSettlement(
        groupId: GroupId,
        creatorId: UserId,
        paidByUserId: UserId,
        receivedByUserId: UserId,
        title: String,
        description: String,
        amount: BigDecimal,
        currency: Currency,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate,
        tabEntryId: TabEntryId? = null,
        recurringSeriesId: RecurringSeriesId? = null,
        recurringOccurrenceDate: LocalDate? = null,
    ): TabEntry {
        // Idempotent replay: see addSplitEntry, including why the lookup is scoped to the group.
        if (tabEntryId != null) {
            tabEntryRepository
                .findByIdOrNull(tabEntryId)
                ?.takeIf { it.groupId == groupId }
                ?.let { return it.toTabEntry() }
        }
        resolveRecurringSlot(groupId, recurringSeriesId, recurringOccurrenceDate)
            ?.let { return it.toTabEntry() }

        val group =
            groupRepository.findGroupById(groupId, creatorId)
                ?: throw GroupNotFoundException()
        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupParticipantNotFoundException(creatorId)
        val payer =
            groupParticipantRepository.findByIdOrNull(paidByUserId)
                ?: throw GroupParticipantNotFoundException(paidByUserId)

        if (paidByUserId == receivedByUserId) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId and receivedByUserId must be different")
        }
        if (amount.signum() <= 0) {
            throw InvalidTabEntryException("SETTLEMENT amount must be greater than zero")
        }
        val participantIds = group.participants.map { it.userId }.toSet()
        if (paidByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId must be a member of the group")
        }
        if (receivedByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT receivedByUserId must be a member of the group")
        }

        validateEntryText(title, description)

        val newTabEntryId = tabEntryId ?: UUID.randomUUID()
        val receiver =
            groupParticipantRepository.findByIdOrNull(receivedByUserId)
                ?: throw GroupParticipantNotFoundException(receivedByUserId)

        tabEntryRepository.insertWithId(
            id = newTabEntryId,
            title = title,
            description = description,
            amount = amount,
            currency = currency.currencyCode,
            exchangeRate = exchangeRate,
            entryType = EntryType.SETTLEMENT.toEntryTypeDatabase().name,
            entryDate = entryDate,
            groupId = groupId,
            creatorId = creatorId,
            paidByUserId = paidByUserId,
            receivedByUserId = receivedByUserId,
            lastModifiedByUserId = creatorId,
            recurringSeriesId = recurringSeriesId,
            recurringOccurrenceDate = recurringOccurrenceDate,
        )
        val savedTabEntry =
            tabEntryRepository.findByIdOrNull(newTabEntryId)
                ?: throw TabEntryNotFoundException()
        saveHistory(savedTabEntry, ChangeType.CREATED, creatorId)
        recordEntryActivity(savedTabEntry, ActivityType.ENTRY_CREATED, creatorId)
        eventPublisher.publish(
            event =
                TabGroupEvent.EntryAdded(
                    tabEntryId = newTabEntryId,
                    groupId = groupId,
                    groupName = group.title,
                    entryKind = TabGroupEvent.EntryKind.SETTLEMENT,
                    entryTitle = title,
                    amount = amount,
                    currencyCode = currency.currencyCode,
                    actorId = creatorId,
                    actorUsername = creator.username,
                    payerUsername = payer.username,
                    payeeUsername = receiver.username,
                    recipientUserIds = group.participants.map { it.userId }.toSet(),
                ),
        )
        return savedTabEntry.toTabEntry()
    }

    /**
     * Writes the occurrence a recurring [rule] owes for [occurrenceDate].
     *
     * Handles all three entry types from the one template, because a series' type is fixed for its
     * whole life — only whether splits or a receiver are written differs.
     *
     * Two things separate this from the hand-created paths above:
     *
     * 1. **It never publishes a [TabGroupEvent].** That is the sole route to the broker, and from
     *    there to push notifications and the notification stream, so skipping it is what makes
     *    generated entries silent. Open group screens still update, via [TabEntryMaterializedEvent].
     * 2. **Idempotency keys off the slot, not an id.** A client that rendered this occurrence
     *    offline and let the user edit it may already have claimed the slot; if so this returns that
     *    row untouched. Trying to insert anyway would hit `uq_tab_entries_recurring_series_occurrence`.
     *    [OccurrenceWrite.created] is how the caller tells the two apart, so the sweep can report
     *    what it actually wrote rather than what it was asked to consider.
     *
     * Membership of the payer, receiver and split participants is validated by the caller against
     * the group's *current* members before this is reached — a template can go stale when someone
     * leaves, and materializing then would break the same invariant the create paths enforce.
     *
     * [Propagation.MANDATORY] because the caller owns the transaction that also advances the rule's
     * cursor: writing an occurrence without moving the cursor would generate it again tomorrow.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    internal fun materializeOccurrence(
        rule: RecurringRuleEntity,
        entryType: EntryType,
        groupId: GroupId,
        occurrenceDate: LocalDate,
        exchangeRate: BigDecimal?,
    ): OccurrenceWrite {
        tabEntryRepository.findByRecurringSlot(rule.seriesId, occurrenceDate)?.let {
            return OccurrenceWrite(it.toTabEntry(), created = false)
        }

        val isSettlement = entryType == EntryType.SETTLEMENT
        val newTabEntryId = UUID.randomUUID()

        tabEntryRepository.insertWithId(
            id = newTabEntryId,
            title = rule.title,
            description = rule.description,
            amount = rule.amount,
            currency = rule.currency.currencyCode,
            exchangeRate = exchangeRate,
            entryType = entryType.toEntryTypeDatabase().name,
            entryDate = occurrenceDate,
            groupId = groupId,
            // No system participant exists, and these columns are NOT NULL foreign keys, so the
            // person who set the series up is credited for the entries it produces.
            creatorId = rule.createdByUserId,
            paidByUserId = rule.paidByUserId,
            receivedByUserId = rule.receivedByUserId.takeIf { isSettlement },
            lastModifiedByUserId = rule.createdByUserId,
            recurringSeriesId = rule.seriesId,
            recurringOccurrenceDate = occurrenceDate,
        )
        if (!isSettlement) {
            rule.templateSplits.forEach { split ->
                tabEntrySplitRepository.insertWithId(
                    id = UUID.randomUUID(),
                    tabEntryId = newTabEntryId,
                    participantId = split.participantId,
                    splitType = split.splitType.name,
                    value = split.value,
                    resolvedAmount = split.resolvedAmount,
                )
            }
        }

        val savedTabEntry =
            tabEntryRepository.findByIdOrNull(newTabEntryId)
                ?: throw TabEntryNotFoundException()
        saveHistory(savedTabEntry, ChangeType.CREATED, rule.createdByUserId)
        recordEntryActivity(savedTabEntry, ActivityType.ENTRY_CREATED, rule.createdByUserId)

        val tabEntry = savedTabEntry.toTabEntry()
        applicationEventPublisher.publishEvent(TabEntryMaterializedEvent(groupId, tabEntry))
        return OccurrenceWrite(tabEntry, created = true)
    }

    /**
     * Unlike the other nullable parameters (null = leave unchanged), [exchangeRate] is always
     * written: the client owns the keep-vs-re-snapshot decision and sends the full value on every
     * update, and null is itself meaningful (entry switched back to the group's own currency).
     */
    @Transactional
    fun updateExpense(
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId? = null,
        title: String? = null,
        description: String? = null,
        amount: BigDecimal? = null,
        currency: Currency? = null,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate? = null,
        splits: List<TabEntrySplit>? = null,
    ): TabEntry =
        updateSplitEntry(
            EntryType.EXPENSE,
            tabEntryId,
            modifiedByUserId,
            paidByUserId,
            title,
            description,
            amount,
            currency,
            exchangeRate,
            entryDate,
            splits,
        )

    /** [exchangeRate] is always written on update — see [updateExpense]. */
    @Transactional
    fun updateIncome(
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId? = null,
        title: String? = null,
        description: String? = null,
        amount: BigDecimal? = null,
        currency: Currency? = null,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate? = null,
        splits: List<TabEntrySplit>? = null,
    ): TabEntry =
        updateSplitEntry(
            EntryType.INCOME,
            tabEntryId,
            modifiedByUserId,
            paidByUserId,
            title,
            description,
            amount,
            currency,
            exchangeRate,
            entryDate,
            splits,
        )

    /** [exchangeRate] is always written on update — see [updateExpense]. */
    @Transactional
    fun updateSettlement(
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId? = null,
        receivedByUserId: UserId? = null,
        title: String? = null,
        description: String? = null,
        amount: BigDecimal? = null,
        currency: Currency? = null,
        exchangeRate: BigDecimal? = null,
        entryDate: LocalDate? = null,
    ): TabEntry {
        val existingTabEntry =
            tabEntryRepository.findByIdOrNull(tabEntryId)
                ?: throw TabEntryNotFoundException()

        if (existingTabEntry.isDeleted) throw TabEntryNotFoundException()

        if (existingTabEntry.entryType.toEntryType() != EntryType.SETTLEMENT) {
            throw InvalidTabEntryException("Cannot update a non-SETTLEMENT entry as a SETTLEMENT")
        }

        val modifiedByUser =
            groupParticipantRepository.findByIdOrNull(modifiedByUserId)
                ?: throw GroupParticipantNotFoundException(modifiedByUserId)

        val group =
            groupRepository.findGroupById(existingTabEntry.groupId, modifiedByUserId)
                ?: throw GroupNotFoundException()

        val resolvedPaidByUserId = paidByUserId ?: existingTabEntry.paidByUserId
        val resolvedReceivedByUserId = receivedByUserId ?: existingTabEntry.receivedByUserId

        if (resolvedPaidByUserId == resolvedReceivedByUserId) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId and receivedByUserId must be different")
        }
        amount?.let {
            if (it.signum() <= 0) {
                throw InvalidTabEntryException("SETTLEMENT amount must be greater than zero")
            }
        }
        val participantIds = group.participants.map { it.userId }.toSet()
        if (resolvedPaidByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId must be a member of the group")
        }
        if (resolvedReceivedByUserId != null && resolvedReceivedByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT receivedByUserId must be a member of the group")
        }

        validateEntryText(title, description)

        // Taken before the assignments below: the entity is mutated in place, so once the first
        // field is written the old value is gone and the activity diff would report "x -> x".
        val before = existingTabEntry.snapshotForDiff()

        title?.let { existingTabEntry.title = it }
        description?.let { existingTabEntry.description = it }
        amount?.let { existingTabEntry.amount = it }
        currency?.let { existingTabEntry.currency = it }
        // Full replacement, not null-means-keep — see updateSplitEntry.
        existingTabEntry.exchangeRate = exchangeRate
        entryDate?.let { existingTabEntry.entryDate = it }

        paidByUserId?.let { userId ->
            val paidByUser =
                groupParticipantRepository.findByIdOrNull(userId)
                    ?: throw GroupParticipantNotFoundException(userId)
            existingTabEntry.paidByUserId = userId
            existingTabEntry.paidBy = paidByUser
        }

        receivedByUserId?.let { userId ->
            if (userId != existingTabEntry.receivedByUserId) {
                val receivedByUser =
                    groupParticipantRepository.findByIdOrNull(userId)
                        ?: throw GroupParticipantNotFoundException(userId)
                existingTabEntry.receivedByUserId = userId
                existingTabEntry.receivedBy = receivedByUser
            }
        }

        existingTabEntry.lastModifiedByUserId = modifiedByUserId
        existingTabEntry.lastModifiedBy = modifiedByUser

        val savedTabEntry = tabEntryRepository.save(existingTabEntry)
        saveHistory(savedTabEntry, ChangeType.UPDATED, modifiedByUserId)
        recordEntryActivity(
            tabEntry = savedTabEntry,
            type = ActivityType.ENTRY_UPDATED,
            actorUserId = modifiedByUserId,
            changes = before.diffAgainst(savedTabEntry),
        )
        eventPublisher.publish(
            event =
                TabGroupEvent.EntryUpdated(
                    tabEntryId = tabEntryId,
                    groupId = savedTabEntry.groupId,
                    groupName = group.title,
                    entryKind = TabGroupEvent.EntryKind.SETTLEMENT,
                    entryTitle = savedTabEntry.title,
                    amount = savedTabEntry.amount,
                    currencyCode = savedTabEntry.currency.currencyCode,
                    actorId = modifiedByUserId,
                    actorUsername = modifiedByUser.username,
                    payerUsername = savedTabEntry.paidBy.username,
                    payeeUsername = savedTabEntry.receivedBy?.username,
                    recipientUserIds = group.participants.map { it.userId }.toSet(),
                ),
        )
        return savedTabEntry.toTabEntry()
    }

    @Transactional
    fun deleteTabEntry(
        tabEntryId: TabEntryId,
        deletedByUserId: UserId,
    ) {
        val existingTabEntry =
            tabEntryRepository.findByIdOrNull(tabEntryId)
                ?: throw TabEntryNotFoundException()

        if (existingTabEntry.isDeleted) {
            throw TabEntryNotFoundException()
        }

        // Verify the user is a member of the group that owns this tab entry.
        // Return TabEntryNotFoundException instead of ForbiddenException to avoid leaking information
        // about the existence of the tab entry.
        val group =
            groupRepository.findGroupById(existingTabEntry.groupId, deletedByUserId)
                ?: throw TabEntryNotFoundException()

        val deletedByUser =
            groupParticipantRepository.findByIdOrNull(deletedByUserId)
                ?: throw GroupParticipantNotFoundException(deletedByUserId)

        existingTabEntry.deletedAt = Instant.now()
        existingTabEntry.deletedByUserId = deletedByUserId
        existingTabEntry.deletedBy = deletedByUser
        existingTabEntry.lastModifiedByUserId = deletedByUserId
        existingTabEntry.lastModifiedBy = deletedByUser

        val savedTabEntry = tabEntryRepository.save(existingTabEntry)

        applicationEventPublisher.publishEvent(
            TabEntryDeletedEvent(
                groupId = savedTabEntry.groupId,
                tabEntryId = savedTabEntry.id!!,
            ),
        )

        saveHistory(savedTabEntry, ChangeType.DELETED, deletedByUserId)
        recordEntryActivity(savedTabEntry, ActivityType.ENTRY_DELETED, deletedByUserId)

        val entryKind = savedTabEntry.entryType.toEntryType().toEntryKind()
        eventPublisher.publish(
            event =
                TabGroupEvent.EntryDeleted(
                    tabEntryId = tabEntryId,
                    groupId = savedTabEntry.groupId,
                    groupName = group.title,
                    entryKind = entryKind,
                    entryTitle = savedTabEntry.title,
                    amount = savedTabEntry.amount,
                    currencyCode = savedTabEntry.currency.currencyCode,
                    actorId = deletedByUserId,
                    actorUsername = deletedByUser.username,
                    payerUsername =
                        savedTabEntry.paidBy.username.takeIf {
                            entryKind ==
                                TabGroupEvent.EntryKind.SETTLEMENT
                        },
                    payeeUsername =
                        savedTabEntry.receivedBy?.username.takeIf {
                            entryKind ==
                                TabGroupEvent.EntryKind.SETTLEMENT
                        },
                    recipientUserIds = group.participants.map { it.userId }.toSet(),
                ),
        )
    }

    /**
     * Reads one entry by id, soft-deleted rows included. Used by the websocket replay path, which
     * has to answer a retried write with the entry's *current* state — a copy frozen when the write
     * first landed would push the client back to a version someone else has since edited past.
     */
    @Transactional(readOnly = true)
    fun getTabEntry(tabEntryId: TabEntryId): TabEntry? =
        tabEntryRepository
            .findByIdOrNull(tabEntryId)
            ?.toTabEntry()

    @Deprecated(message = "This was just the first version, the new method should be pageable.")
    fun getTabEntryHistory(tabEntryId: TabEntryId): List<TabEntryHistory> {
        tabEntryRepository.findByIdOrNull(tabEntryId)
            ?: throw TabEntryNotFoundException()

        val historyEntities =
            tabEntryHistoryRepository.findByTabEntryId(tabEntryId)

        return historyEntities.map { historyEntity ->
            val changedByParticipant =
                groupParticipantRepository
                    .findByIdOrNull(historyEntity.changedByUserId)
                    ?.toGroupParticipant()
                    ?: throw GroupParticipantNotFoundException(historyEntity.changedByUserId)

            val creator =
                groupParticipantRepository
                    .findByIdOrNull(historyEntity.creatorId)
                    ?.toGroupParticipant()
                    ?: throw GroupParticipantNotFoundException(historyEntity.creatorId)

            val paidBy =
                groupParticipantRepository
                    .findByIdOrNull(historyEntity.paidByUserId)
                    ?.toGroupParticipant()
                    ?: throw GroupParticipantNotFoundException(historyEntity.paidByUserId)

            val receivedBy =
                historyEntity.receivedByUserId?.let { receivedByUserId ->
                    groupParticipantRepository
                        .findByIdOrNull(receivedByUserId)
                        ?.toGroupParticipant()
                        ?: throw GroupParticipantNotFoundException(receivedByUserId)
                }

            val splitSnapshots = SplitsSnapshotCodec.parse(historyEntity.splitsSnapshot)
            val splits =
                splitSnapshots.map { snapshot ->
                    val participant =
                        groupParticipantRepository
                            .findByIdOrNull(UUID.fromString(snapshot.participantId))
                            ?.toGroupParticipant()

                    TabEntrySplit(
                        id = UUID.randomUUID(), // History splits don't have persistent IDs
                        participantId = UUID.fromString(snapshot.participantId),
                        participant = participant,
                        split = SplitType.valueOf(snapshot.splitType).toSplit(snapshot.value),
                        resolvedAmount = snapshot.resolvedAmount,
                    )
                }

            val deletedBy =
                if (historyEntity.changeType == ChangeTypeDatabase.DELETED) {
                    changedByParticipant
                } else {
                    null
                }

            historyEntity.toTabEntryHistory(
                changedByParticipant = changedByParticipant,
                creator = creator,
                paidBy = paidBy,
                splits = splits,
                deletedBy = deletedBy,
                receivedBy = receivedBy,
            )
        }
    }

    /**
     * Shared creation logic for EXPENSE and INCOME entries.
     * [splits] must be non-empty; the caller is responsible for passing the correct [entryType].
     */
    private fun addSplitEntry(
        entryType: EntryType,
        groupId: GroupId,
        creatorId: UserId,
        paidByUserId: UserId,
        title: String,
        description: String,
        amount: BigDecimal,
        currency: Currency,
        exchangeRate: BigDecimal?,
        entryDate: LocalDate,
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId?,
        recurringSeriesId: RecurringSeriesId? = null,
        recurringOccurrenceDate: LocalDate? = null,
    ): TabEntry {
        if (splits.isEmpty()) {
            throw InvalidTabEntryException("${entryType.name} entries must have non-empty splits")
        }

        // Idempotent replay: an offline client re-sending a create with the same client-generated
        // id (after reconnect) must not error or double-insert. Return the existing entry as-is.
        //
        // Scoped to the group being written to, because the id is client-supplied and this runs
        // before any authorization: an unscoped lookup hands back the title, amount and
        // participants of any entry on the server to whoever names its id. A mismatch falls through
        // rather than reporting one, so nothing here confirms an id exists elsewhere.
        if (tabEntryId != null) {
            tabEntryRepository
                .findByIdOrNull(tabEntryId)
                ?.takeIf { it.groupId == groupId }
                ?.let { return it.toTabEntry() }
        }
        resolveRecurringSlot(groupId, recurringSeriesId, recurringOccurrenceDate)
            ?.let { return it.toTabEntry() }

        val group =
            groupRepository.findGroupById(groupId, creatorId)
                ?: throw GroupNotFoundException()
        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupParticipantNotFoundException(creatorId)

        // paidBy and every split participant must be a member of THIS group — not merely exist.
        // The update path (updateSplitEntry) already enforces this; creating an entry that
        // attributed payment or split shares to a non-member let any member corrupt balances
        // against arbitrary user IDs leaked via shared groups / DTOs / events.
        val participantIds = group.participants.map { it.userId }.toSet()
        if (paidByUserId !in participantIds) {
            throw InvalidTabEntryException("${entryType.name} paidByUserId must be a member of the group")
        }
        splits.forEach { split ->
            if (split.participantId !in participantIds) {
                throw InvalidTabEntryException("${entryType.name} split participant must be a member of the group")
            }
        }

        validateEntryText(title, description)
        validateSplitAmounts(entryType, amount, splits)

        val newTabEntryId = tabEntryId ?: UUID.randomUUID()

        tabEntryRepository.insertWithId(
            id = newTabEntryId,
            title = title,
            description = description,
            amount = amount,
            currency = currency.currencyCode,
            exchangeRate = exchangeRate,
            entryType = entryType.toEntryTypeDatabase().name,
            entryDate = entryDate,
            groupId = groupId,
            creatorId = creatorId,
            paidByUserId = paidByUserId,
            receivedByUserId = null,
            lastModifiedByUserId = creatorId,
            recurringSeriesId = recurringSeriesId,
            recurringOccurrenceDate = recurringOccurrenceDate,
        )
        splits.forEach { split ->
            tabEntrySplitRepository.insertWithId(
                id = UUID.randomUUID(),
                tabEntryId = newTabEntryId,
                participantId = split.participantId,
                splitType = split.split.toSplitType().name,
                value = split.split.toValue(),
                resolvedAmount = split.resolvedAmount,
            )
        }
        val savedTabEntry =
            tabEntryRepository.findByIdOrNull(newTabEntryId)
                ?: throw TabEntryNotFoundException()
        saveHistory(savedTabEntry, ChangeType.CREATED, creatorId)
        recordEntryActivity(savedTabEntry, ActivityType.ENTRY_CREATED, creatorId)
        eventPublisher.publish(
            event =
                TabGroupEvent.EntryAdded(
                    tabEntryId = newTabEntryId,
                    groupId = groupId,
                    groupName = group.title,
                    entryKind = entryType.toEntryKind(),
                    entryTitle = title,
                    amount = amount,
                    currencyCode = currency.currencyCode,
                    actorId = creatorId,
                    actorUsername = creator.username,
                    recipientUserIds = group.participants.map { it.userId }.toSet(),
                ),
        )
        return savedTabEntry.toTabEntry()
    }

    /**
     * Shared update logic for EXPENSE and INCOME entries.
     * Throws [InvalidTabEntryException] if the stored entry is a SETTLEMENT.
     * [splits], when provided, must be non-empty.
     */
    private fun updateSplitEntry(
        entryType: EntryType,
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId?,
        title: String?,
        description: String?,
        amount: BigDecimal?,
        currency: Currency?,
        exchangeRate: BigDecimal?,
        entryDate: LocalDate?,
        splits: List<TabEntrySplit>?,
    ): TabEntry {
        val existingTabEntry =
            tabEntryRepository.findByIdOrNull(tabEntryId)
                ?: throw TabEntryNotFoundException()

        if (existingTabEntry.isDeleted) throw TabEntryNotFoundException()

        if (existingTabEntry.entryType.toEntryType() == EntryType.SETTLEMENT) {
            throw InvalidTabEntryException("Cannot update a SETTLEMENT entry as a non-SETTLEMENT")
        }

        if (splits != null && splits.isEmpty()) {
            throw InvalidTabEntryException("${entryType.name} entries must have non-empty splits")
        }

        val modifiedByUser =
            groupParticipantRepository.findByIdOrNull(modifiedByUserId)
                ?: throw GroupParticipantNotFoundException(modifiedByUserId)

        val group =
            groupRepository.findGroupById(existingTabEntry.groupId, modifiedByUserId)
                ?: throw GroupNotFoundException()

        val participantIds = group.participants.map { it.userId }.toSet()

        paidByUserId?.let { id ->
            if (id !in participantIds) {
                throw InvalidTabEntryException("${entryType.name} paidByUserId must be a member of the group")
            }
        }

        splits?.forEach { split ->
            if (split.participantId !in participantIds) {
                throw InvalidTabEntryException("${entryType.name} split participant must be a member of the group")
            }
        }

        validateEntryText(title, description)
        amount?.let { newAmount ->
            if (newAmount.signum() <= 0) {
                throw InvalidTabEntryException("${entryType.name} amount must be greater than zero")
            }
        }
        // Whenever splits are (re)sent, they must still reconcile to the entry total — otherwise a
        // client could push resolved amounts that don't sum to `amount` and skew every balance.
        splits?.let { newSplits ->
            validateSplitAmounts(entryType, amount ?: existingTabEntry.amount, newSplits)
        }

        // Taken before the assignments below, and before splits are cleared further down: the
        // entity is mutated in place, so the old values only exist until the first write.
        val before = existingTabEntry.snapshotForDiff()

        title?.let { existingTabEntry.title = it }
        description?.let { existingTabEntry.description = it }
        amount?.let { existingTabEntry.amount = it }
        currency?.let { existingTabEntry.currency = it }
        // Full replacement, not null-means-keep: the client owns the keep-vs-re-snapshot decision
        // and null is meaningful (entry back in the group's own currency).
        existingTabEntry.exchangeRate = exchangeRate
        entryDate?.let { existingTabEntry.entryDate = it }

        paidByUserId?.let { userId ->
            val paidByUser =
                groupParticipantRepository.findByIdOrNull(userId)
                    ?: throw GroupParticipantNotFoundException(userId)
            existingTabEntry.paidByUserId = userId
            existingTabEntry.paidBy = paidByUser
        }

        // Non-settlement entries must never have a receiver
        existingTabEntry.receivedByUserId = null
        existingTabEntry.receivedBy = null

        splits?.let { newSplits ->
            // Clear existing splits (orphanRemoval will delete them)
            existingTabEntry.splits.clear()

            val tabEntrySplitEntities =
                newSplits.map { split ->
                    val participant =
                        groupParticipantRepository.findByIdOrNull(split.participantId)
                            ?: throw GroupParticipantNotFoundException(split.participantId)

                    TabEntrySplitEntity(
                        tabEntryId = tabEntryId,
                        participantId = split.participantId,
                        participant = participant,
                        splitType = split.split.toSplitType(),
                        value = split.split.toValue(),
                        resolvedAmount = split.resolvedAmount,
                    )
                }
            existingTabEntry.splits.addAll(tabEntrySplitEntities)
        }

        existingTabEntry.lastModifiedByUserId = modifiedByUserId
        existingTabEntry.lastModifiedBy = modifiedByUser

        val savedTabEntry = tabEntryRepository.save(existingTabEntry)
        saveHistory(savedTabEntry, ChangeType.UPDATED, modifiedByUserId)
        recordEntryActivity(
            tabEntry = savedTabEntry,
            type = ActivityType.ENTRY_UPDATED,
            actorUserId = modifiedByUserId,
            changes = before.diffAgainst(savedTabEntry),
        )
        eventPublisher.publish(
            event =
                TabGroupEvent.EntryUpdated(
                    tabEntryId = tabEntryId,
                    groupId = savedTabEntry.groupId,
                    groupName = group.title,
                    entryKind = entryType.toEntryKind(),
                    entryTitle = savedTabEntry.title,
                    amount = savedTabEntry.amount,
                    currencyCode = savedTabEntry.currency.currencyCode,
                    actorId = modifiedByUserId,
                    actorUsername = modifiedByUser.username,
                    recipientUserIds = group.participants.map { it.userId }.toSet(),
                ),
        )
        return savedTabEntry.toTabEntry()
    }

    /**
     * Resolves the recurring slot a client is claiming, or null when this is an ordinary entry.
     *
     * This is how an occurrence a client rendered offline, and the user then edited, converges with
     * the one the sweep would have written: the pair identifies a slot, and the slot already being
     * filled means the answer is "here is that entry", not "here is a second one". The unique index
     * behind `(recurring_series_id, recurring_occurrence_date)` is the backstop if two writers reach
     * the insert at once.
     *
     * The series must belong to the group being written to. Without that check a member could point
     * an entry at a series in a group they are not in, claiming a slot there and quietly stopping
     * that group's next occurrence from ever being written.
     */
    private fun resolveRecurringSlot(
        groupId: GroupId,
        recurringSeriesId: RecurringSeriesId?,
        recurringOccurrenceDate: LocalDate?,
    ): TabEntryEntity? {
        if (recurringSeriesId == null && recurringOccurrenceDate == null) return null
        if (recurringSeriesId == null || recurringOccurrenceDate == null) {
            throw InvalidTabEntryException(
                "recurringSeriesId and recurringOccurrenceDate must be sent together",
            )
        }

        recurringSeriesRepository
            .findByIdOrNull(recurringSeriesId)
            ?.takeIf { it.groupId == groupId }
            ?: throw InvalidTabEntryException("recurringSeriesId is not a series of this group")

        return tabEntryRepository.findByRecurringSlot(recurringSeriesId, recurringOccurrenceDate)
    }

    // Guards against over-length text reaching the native INSERT, where the only backstop is the DB
    // column width — an unbounded title/description would surface as a 500 instead of a clean error.
    // Module-visible so RecurringSeriesService validates a template exactly as a one-off entry is
    // validated, rather than growing a second copy of the limits that could drift from these.
    internal fun validateEntryText(
        title: String?,
        description: String?,
    ) {
        if (title != null && title.length > MAX_TITLE_LENGTH) {
            throw InvalidTabEntryException("title must be at most $MAX_TITLE_LENGTH characters")
        }
        if (description != null && description.length > MAX_DESCRIPTION_LENGTH) {
            throw InvalidTabEntryException("description must be at most $MAX_DESCRIPTION_LENGTH characters")
        }
    }

    // Server-side integrity for EXPENSE/INCOME: the client-supplied resolvedAmounts are what actually
    // drive balances, so they must be non-negative, name each participant once, and reconcile to the
    // entry total. Without this a member could post negative expenses or splits that don't sum to the
    // amount and skew every balance in the group.
    // Module-visible for the same reason as validateEntryText: a recurring template's splits are
    // validated once at creation with exactly this rule, including the same tolerance.
    internal fun validateSplitAmounts(
        entryType: EntryType,
        amount: BigDecimal,
        splits: List<TabEntrySplit>,
    ) {
        if (amount.signum() <= 0) {
            throw InvalidTabEntryException("${entryType.name} amount must be greater than zero")
        }
        if (splits.any { it.resolvedAmount.signum() < 0 }) {
            throw InvalidTabEntryException("${entryType.name} split amounts must not be negative")
        }
        if (splits.map { it.participantId }.toSet().size != splits.size) {
            throw InvalidTabEntryException("${entryType.name} splits must not repeat a participant")
        }
        val splitSum = splits.fold(BigDecimal.ZERO) { acc, split -> acc + split.resolvedAmount }
        if ((splitSum - amount).abs() > SPLIT_SUM_TOLERANCE) {
            throw InvalidTabEntryException("${entryType.name} split amounts must sum to the entry amount")
        }
    }

    private fun saveHistory(
        tabEntry: TabEntryEntity,
        changeType: ChangeType,
        changedByUserId: UserId,
    ) {
        val historyEntity =
            TabEntryHistoryEntity(
                tabEntryId = tabEntry.id!!,
                groupId = tabEntry.groupId,
                version = tabEntry.version,
                changeType = changeType.toChangeTypeDatabase(),
                changedAt = Instant.now(),
                changedByUserId = changedByUserId,
                title = tabEntry.title,
                description = tabEntry.description,
                amount = tabEntry.amount,
                currency = tabEntry.currency,
                exchangeRate = tabEntry.exchangeRate,
                entryType = tabEntry.entryType,
                entryDate = tabEntry.entryDate,
                paidByUserId = tabEntry.paidByUserId,
                receivedByUserId = tabEntry.receivedByUserId,
                creatorId = tabEntry.creatorId,
                originalCreatedAt = tabEntry.createdAt,
                splitsSnapshot = tabEntry.splits.toSplitsSnapshotJson(),
                recurringSeriesId = tabEntry.recurringSeriesId,
                recurringOccurrenceDate = tabEntry.recurringOccurrenceDate,
            )

        tabEntryHistoryRepository.save(historyEntity)
    }

    /**
     * The activity-feed counterpart of [saveHistory]: same three moments, but an event rather than a
     * state snapshot. Written inside the caller's transaction so a rollback takes it with it.
     */
    private fun recordEntryActivity(
        tabEntry: TabEntryEntity,
        type: ActivityType,
        actorUserId: UserId,
        changes: List<GroupActivityService.ActivityChange> = emptyList(),
    ) {
        groupActivityService.record(
            groupId = tabEntry.groupId,
            actorUserId = actorUserId,
            type = type,
            tabEntryId = tabEntry.id!!,
            entryType = tabEntry.entryType,
            entryTitle = tabEntry.title,
            amount = tabEntry.amount,
            currency = tabEntry.currency.currencyCode,
            entryVersion = tabEntry.version,
            changes = changes,
        )
    }

    /**
     * The subset of a tab entry the activity feed reports changes for, captured before the entity
     * is mutated. Splits collapse to a comparable key rather than a full copy — the feed only ever
     * says *that* the distribution changed, never how.
     */
    private class EntryDiffSnapshot(
        val title: String,
        val description: String,
        val amount: BigDecimal,
        val currency: Currency,
        val exchangeRate: BigDecimal?,
        val entryDate: LocalDate,
        val paidByUserId: UserId,
        val receivedByUserId: UserId?,
        val splitsKey: Set<String>,
    ) {
        fun diffAgainst(after: TabEntryEntity): List<GroupActivityService.ActivityChange> {
            val changes = mutableListOf<GroupActivityService.ActivityChange>()

            fun compare(
                field: ActivityChangeField,
                old: Any?,
                new: Any?,
            ) {
                if (old != new) {
                    changes +=
                        GroupActivityService.ActivityChange(
                            field = field,
                            oldValue = old?.toString(),
                            newValue = new?.toString(),
                        )
                }
            }

            compare(ActivityChangeField.TITLE, title, after.title)
            compare(ActivityChangeField.DESCRIPTION, description, after.description)
            // compareTo, not equals: BigDecimal("10.0") != BigDecimal("10.00") but nothing changed
            // for the user, and a spurious row would show "10.0 -> 10.00" in the feed.
            if (amount.compareTo(after.amount) != 0) {
                compare(ActivityChangeField.AMOUNT, amount, after.amount)
            }
            compare(ActivityChangeField.CURRENCY, currency.currencyCode, after.currency.currencyCode)
            if (!exchangeRate.isSameNumberAs(after.exchangeRate)) {
                compare(ActivityChangeField.EXCHANGE_RATE, exchangeRate, after.exchangeRate)
            }
            compare(ActivityChangeField.ENTRY_DATE, entryDate, after.entryDate)
            // Raw ids on purpose: the client resolves names locally, so a later rename cannot make
            // an old activity row claim the wrong person paid.
            compare(ActivityChangeField.PAID_BY, paidByUserId, after.paidByUserId)
            compare(ActivityChangeField.RECEIVED_BY, receivedByUserId, after.receivedByUserId)

            if (splitsKey != after.splitsDiffKey()) {
                // Flag only — null/null. See ActivityChangeField.SPLITS.
                changes += GroupActivityService.ActivityChange(field = ActivityChangeField.SPLITS)
            }

            return changes
        }

        private fun BigDecimal?.isSameNumberAs(other: BigDecimal?): Boolean =
            when {
                this == null || other == null -> this == other
                else -> this.compareTo(other) == 0
            }
    }

    private fun TabEntryEntity.snapshotForDiff(): EntryDiffSnapshot =
        EntryDiffSnapshot(
            title = title,
            description = description,
            amount = amount,
            currency = currency,
            exchangeRate = exchangeRate,
            entryDate = entryDate,
            paidByUserId = paidByUserId,
            receivedByUserId = receivedByUserId,
            splitsKey = splitsDiffKey(),
        )
}

/**
 * The outcome of one [TabEntryService.materializeOccurrence] call.
 *
 * [created] is `false` when the slot was already occupied — by a soft-deleted occurrence, which keeps
 * its slot claimed forever, or by a client that promoted its offline placeholder first. The entry is
 * returned either way; only the sweep's tally distinguishes them, so it can report rows it wrote
 * rather than slots it considered.
 */
internal data class OccurrenceWrite(
    val entry: TabEntry,
    val created: Boolean,
)

/**
 * How the entry is divided: who is in it, on what basis, and with what input value.
 *
 * `resolvedAmount` is deliberately *not* part of the key. It is derived (total × distribution), so it
 * moves whenever the total does — including it made every amount edit also claim the split changed,
 * on top of the AMOUNT row that already says exactly that.
 *
 * Normalised to the persisted scale rather than via `stripTrailingZeros`, which collapses trailing
 * zeros but not excess precision: the "before" side is read back from a `NUMERIC(19,4)` column while
 * the "after" side still holds the raw client value, so an unrounded share compared as a different
 * distribution on every single update.
 */
private fun TabEntryEntity.splitsDiffKey(): Set<String> =
    splits
        .map { split ->
            "${split.participantId}|${split.splitType}|" +
                split.value
                    .setScale(SPLIT_VALUE_SCALE, RoundingMode.HALF_UP)
                    .toPlainString()
        }.toSet()

/** Matches the `scale` on `TabEntrySplitEntity.value`, so a database round-trip cannot shift the key. */
private const val SPLIT_VALUE_SCALE = 4

private fun EntryType.toEntryKind(): TabGroupEvent.EntryKind =
    when (this) {
        EntryType.EXPENSE -> TabGroupEvent.EntryKind.EXPENSE
        EntryType.INCOME -> TabGroupEvent.EntryKind.INCOME
        EntryType.SETTLEMENT -> TabGroupEvent.EntryKind.SETTLEMENT
    }
