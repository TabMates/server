package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.TabEntryDeletedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
import de.tabmates.server.groups.domain.model.ChangeType
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.TabEntryHistory
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryHistoryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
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
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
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
) {
    @Transactional
    fun addExpense(
        groupId: GroupId,
        creatorId: UserId,
        paidByUserId: UserId,
        title: String,
        description: String,
        amount: BigDecimal,
        currency: Currency,
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId? = null,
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
            splits,
            tabEntryId,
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
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId? = null,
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
            splits,
            tabEntryId,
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
        tabEntryId: TabEntryId? = null,
    ): TabEntry {
        val group =
            groupRepository.findGroupById(groupId, creatorId)
                ?: throw GroupNotFoundException()
        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupParticipantNotFoundException(creatorId)
        val paidByUser =
            groupParticipantRepository.findByIdOrNull(paidByUserId)
                ?: throw GroupParticipantNotFoundException(paidByUserId)

        if (paidByUserId == receivedByUserId) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId and receivedByUserId must be different")
        }
        val participantIds = group.participants.map { it.userId }.toSet()
        if (paidByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId must be a member of the group")
        }
        if (receivedByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT receivedByUserId must be a member of the group")
        }

        val newTabEntryId = tabEntryId ?: UUID.randomUUID()
        val receivedByUser =
            groupParticipantRepository.findByIdOrNull(receivedByUserId)
                ?: throw GroupParticipantNotFoundException(receivedByUserId)

        val tabEntry =
            TabEntryEntity(
                id = newTabEntryId,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                entryType = EntryType.SETTLEMENT.toEntryTypeDatabase(),
                groupId = groupId,
                group = group,
                creatorId = creatorId,
                creator = creator,
                paidByUserId = paidByUserId,
                paidBy = paidByUser,
                receivedByUserId = receivedByUserId,
                receivedBy = receivedByUser,
                splits = mutableListOf(),
                lastModifiedByUserId = creatorId,
                lastModifiedBy = creator,
            )

        val savedTabEntry = tabEntryRepository.save(tabEntry)
        saveHistory(savedTabEntry, ChangeType.CREATED, creatorId)
        eventPublisher.publish(
            event =
                TabGroupEvent.NewEntry(
                    creatorId = creatorId,
                    creatorUsername = creator.username,
                    userIdsInGroup = group.participants.map { it.userId }.toSet(),
                    groupId = groupId,
                ),
        )
        return savedTabEntry.toTabEntry()
    }

    @Transactional
    fun updateExpense(
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId? = null,
        title: String? = null,
        description: String? = null,
        amount: BigDecimal? = null,
        currency: Currency? = null,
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
            splits,
        )

    @Transactional
    fun updateIncome(
        tabEntryId: TabEntryId,
        modifiedByUserId: UserId,
        paidByUserId: UserId? = null,
        title: String? = null,
        description: String? = null,
        amount: BigDecimal? = null,
        currency: Currency? = null,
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
            splits,
        )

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
        val participantIds = group.participants.map { it.userId }.toSet()
        if (resolvedPaidByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT paidByUserId must be a member of the group")
        }
        if (resolvedReceivedByUserId != null && resolvedReceivedByUserId !in participantIds) {
            throw InvalidTabEntryException("SETTLEMENT receivedByUserId must be a member of the group")
        }

        title?.let { existingTabEntry.title = it }
        description?.let { existingTabEntry.description = it }
        amount?.let { existingTabEntry.amount = it }
        currency?.let { existingTabEntry.currency = it }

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
    }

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

            val splitSnapshots = parseSplitsSnapshot(historyEntity.splitsSnapshot)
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
        splits: List<TabEntrySplit>,
        tabEntryId: TabEntryId?,
    ): TabEntry {
        if (splits.isEmpty()) {
            throw InvalidTabEntryException("${entryType.name} entries must have non-empty splits")
        }

        val group =
            groupRepository.findGroupById(groupId, creatorId)
                ?: throw GroupNotFoundException()
        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupParticipantNotFoundException(creatorId)
        val paidByUser =
            groupParticipantRepository.findByIdOrNull(paidByUserId)
                ?: throw GroupParticipantNotFoundException(paidByUserId)

        val newTabEntryId = tabEntryId ?: UUID.randomUUID()

        val tabEntrySplitEntities =
            splits
                .map { split ->
                    val participant =
                        groupParticipantRepository.findByIdOrNull(split.participantId)
                            ?: throw GroupParticipantNotFoundException(split.participantId)

                    TabEntrySplitEntity(
                        tabEntryId = newTabEntryId,
                        participantId = split.participantId,
                        participant = participant,
                        splitType = split.split.toSplitType(),
                        value = split.split.toValue(),
                        resolvedAmount = split.resolvedAmount,
                    )
                }.toMutableList()

        val tabEntry =
            TabEntryEntity(
                id = newTabEntryId,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                entryType = entryType.toEntryTypeDatabase(),
                groupId = groupId,
                group = group,
                creatorId = creatorId,
                creator = creator,
                paidByUserId = paidByUserId,
                paidBy = paidByUser,
                receivedByUserId = null,
                receivedBy = null,
                splits = tabEntrySplitEntities,
                lastModifiedByUserId = creatorId,
                lastModifiedBy = creator,
            )

        val savedTabEntry = tabEntryRepository.save(tabEntry)
        saveHistory(savedTabEntry, ChangeType.CREATED, creatorId)
        eventPublisher.publish(
            event =
                TabGroupEvent.NewEntry(
                    creatorId = creatorId,
                    creatorUsername = creator.username,
                    userIdsInGroup = group.participants.map { it.userId }.toSet(),
                    groupId = groupId,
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

        title?.let { existingTabEntry.title = it }
        description?.let { existingTabEntry.description = it }
        amount?.let { existingTabEntry.amount = it }
        currency?.let { existingTabEntry.currency = it }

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
        return savedTabEntry.toTabEntry()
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
                entryType = tabEntry.entryType,
                paidByUserId = tabEntry.paidByUserId,
                receivedByUserId = tabEntry.receivedByUserId,
                creatorId = tabEntry.creatorId,
                originalCreatedAt = tabEntry.createdAt,
                splitsSnapshot = tabEntry.splits.toSplitsSnapshotJson(),
            )

        tabEntryHistoryRepository.save(historyEntity)
    }

    private fun parseSplitsSnapshot(json: String): List<SplitSnapshotData> {
        if (json.isBlank() || json == "[]") return emptyList()

        val objectMapper =
            tools.jackson.databind.json.JsonMapper
                .builder()
                .addModule(
                    tools.jackson.module.kotlin
                        .kotlinModule(),
                ).build()
        return objectMapper.readValue(
            json,
            objectMapper.typeFactory.constructCollectionType(List::class.java, SplitSnapshotData::class.java),
        )
    }

    private fun List<TabEntrySplitEntity>.toSplitsSnapshotJson(): String {
        val snapshots =
            this.map { split ->
                mapOf(
                    "participantId" to split.participantId.toString(),
                    "splitType" to split.splitType.name,
                    "value" to split.value,
                    "resolvedAmount" to split.resolvedAmount,
                )
            }
        val objectMapper =
            tools.jackson.databind.json.JsonMapper
                .builder()
                .addModule(
                    tools.jackson.module.kotlin
                        .kotlinModule(),
                ).build()
        return objectMapper.writeValueAsString(snapshots)
    }
}

private data class SplitSnapshotData(
    val participantId: String,
    val splitType: String,
    val value: BigDecimal,
    val resolvedAmount: BigDecimal,
)
