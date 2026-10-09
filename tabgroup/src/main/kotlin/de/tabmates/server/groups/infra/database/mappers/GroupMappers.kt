package de.tabmates.server.groups.infra.database.mappers

import de.tabmates.server.groups.domain.model.ChangeType
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.Group
import de.tabmates.server.groups.domain.model.GroupParticipant
import de.tabmates.server.groups.domain.model.Split
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.TabEntryHistory
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryHistoryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ChangeTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.SplitType
import java.math.BigDecimal

fun GroupEntity.toGroup(lastTabEntry: TabEntry? = null): Group {
    return Group(
        id = this.id!!,
        title = this.title,
        description = this.description,
        defaultCurrency = this.defaultCurrency,
        participants =
            this.participants
                .map {
                    it.toGroupParticipant()
                }.toSet(),
        creator = this.creator.toGroupParticipant(),
        inviteToken = this.inviteToken,
        lastActivityAt = lastTabEntry?.createdAt ?: createdAt,
        createdAt = this.createdAt,
    )
}

fun GroupParticipantEntity.toGroupParticipant(): GroupParticipant {
    return GroupParticipant(
        userId = userId,
        username = username,
        email = email,
        userType = userType.toUserType(),
    )
}

fun GroupParticipant.toGroupParticipantEntity(): GroupParticipantEntity {
    return GroupParticipantEntity(
        userId = userId,
        username = username,
        email = email,
        userType = userType.toUserTypeDatabase(),
    )
}

fun TabEntryEntity.toTabEntry(): TabEntry {
    val id = id!!
    val creator = creator.toGroupParticipant()
    val paidBy = paidBy.toGroupParticipant()
    val lastModifiedBy = lastModifiedBy.toGroupParticipant()
    val deletedBy = deletedBy?.toGroupParticipant()
    return when (entryType) {
        EntryTypeDatabase.EXPENSE -> {
            TabEntry.Expense(
                id = id,
                groupId = groupId,
                creator = creator,
                paidBy = paidBy,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                splits = splits.map { it.toTabEntrySplit() },
                entryDate = entryDate,
                createdAt = createdAt,
                lastModifiedAt = lastModifiedAt,
                lastModifiedBy = lastModifiedBy,
                version = version,
                deletedAt = deletedAt,
                deletedBy = deletedBy,
                recurringSeriesId = recurringSeriesId,
                recurringOccurrenceDate = recurringOccurrenceDate,
            )
        }

        EntryTypeDatabase.INCOME -> {
            TabEntry.Income(
                id = id,
                groupId = groupId,
                creator = creator,
                paidBy = paidBy,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                splits = splits.map { it.toTabEntrySplit() },
                entryDate = entryDate,
                createdAt = createdAt,
                lastModifiedAt = lastModifiedAt,
                lastModifiedBy = lastModifiedBy,
                version = version,
                deletedAt = deletedAt,
                deletedBy = deletedBy,
                recurringSeriesId = recurringSeriesId,
                recurringOccurrenceDate = recurringOccurrenceDate,
            )
        }

        EntryTypeDatabase.SETTLEMENT -> {
            TabEntry.Settlement(
                id = id,
                groupId = groupId,
                creator = creator,
                paidBy = paidBy,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                receivedBy =
                    checkNotNull(receivedBy) { "SETTLEMENT entity $id is missing receivedBy" }
                        .toGroupParticipant(),
                entryDate = entryDate,
                createdAt = createdAt,
                lastModifiedAt = lastModifiedAt,
                lastModifiedBy = lastModifiedBy,
                version = version,
                deletedAt = deletedAt,
                deletedBy = deletedBy,
                recurringSeriesId = recurringSeriesId,
                recurringOccurrenceDate = recurringOccurrenceDate,
            )
        }
    }
}

fun TabEntrySplitEntity.toTabEntrySplit(): TabEntrySplit {
    return TabEntrySplit(
        id = id!!,
        participantId = participantId,
        participant = participant?.toGroupParticipant(),
        split = splitType.toSplit(value),
        resolvedAmount = resolvedAmount,
    )
}

fun SplitType.toSplit(value: BigDecimal): Split {
    return when (this) {
        SplitType.EQUAL -> Split.Equal
        SplitType.EXACT_AMOUNT -> Split.ExactAmount(value)
        SplitType.PERCENTAGE -> Split.Percentage(value)
        SplitType.SHARES -> Split.Shares(value)
    }
}

fun Split.toSplitType(): SplitType {
    return when (this) {
        Split.Equal -> SplitType.EQUAL
        is Split.ExactAmount -> SplitType.EXACT_AMOUNT
        is Split.Percentage -> SplitType.PERCENTAGE
        is Split.Shares -> SplitType.SHARES
    }
}

fun Split.toValue(): BigDecimal {
    return when (this) {
        Split.Equal -> BigDecimal.ZERO
        is Split.ExactAmount -> amount
        is Split.Percentage -> percentage
        is Split.Shares -> shares
    }
}

fun UserTypeDatabase.toUserType(): UserType {
    return when (this) {
        UserTypeDatabase.REGISTERED -> UserType.REGISTERED
        UserTypeDatabase.ANONYMOUS -> UserType.ANONYMOUS
        UserTypeDatabase.PLACEHOLDER -> UserType.PLACEHOLDER
        UserTypeDatabase.DELETED -> UserType.DELETED
    }
}

fun UserType.toUserTypeDatabase(): UserTypeDatabase {
    return when (this) {
        UserType.REGISTERED -> UserTypeDatabase.REGISTERED
        UserType.ANONYMOUS -> UserTypeDatabase.ANONYMOUS
        UserType.PLACEHOLDER -> UserTypeDatabase.PLACEHOLDER
        UserType.DELETED -> UserTypeDatabase.DELETED
    }
}

fun TabEntryHistoryEntity.toTabEntryHistory(
    changedByParticipant: GroupParticipant,
    creator: GroupParticipant,
    paidBy: GroupParticipant,
    splits: List<TabEntrySplit>,
    deletedBy: GroupParticipant? = null,
    receivedBy: GroupParticipant? = null,
): TabEntryHistory {
    val tabEntry =
        when (entryType) {
            EntryTypeDatabase.EXPENSE -> {
                TabEntry.Expense(
                    id = tabEntryId,
                    groupId = groupId,
                    creator = creator,
                    paidBy = paidBy,
                    title = title,
                    description = description,
                    amount = amount,
                    currency = currency,
                    exchangeRate = exchangeRate,
                    splits = splits,
                    entryDate = entryDate,
                    createdAt = originalCreatedAt,
                    lastModifiedAt = changedAt,
                    lastModifiedBy = changedByParticipant,
                    version = version,
                    deletedAt = if (changeType == ChangeTypeDatabase.DELETED) changedAt else null,
                    deletedBy = deletedBy,
                    recurringSeriesId = recurringSeriesId,
                    recurringOccurrenceDate = recurringOccurrenceDate,
                )
            }

            EntryTypeDatabase.INCOME -> {
                TabEntry.Income(
                    id = tabEntryId,
                    groupId = groupId,
                    creator = creator,
                    paidBy = paidBy,
                    title = title,
                    description = description,
                    amount = amount,
                    currency = currency,
                    exchangeRate = exchangeRate,
                    splits = splits,
                    entryDate = entryDate,
                    createdAt = originalCreatedAt,
                    lastModifiedAt = changedAt,
                    lastModifiedBy = changedByParticipant,
                    version = version,
                    deletedAt = if (changeType == ChangeTypeDatabase.DELETED) changedAt else null,
                    deletedBy = deletedBy,
                    recurringSeriesId = recurringSeriesId,
                    recurringOccurrenceDate = recurringOccurrenceDate,
                )
            }

            EntryTypeDatabase.SETTLEMENT -> {
                TabEntry.Settlement(
                    id = tabEntryId,
                    groupId = groupId,
                    creator = creator,
                    paidBy = paidBy,
                    title = title,
                    description = description,
                    amount = amount,
                    currency = currency,
                    exchangeRate = exchangeRate,
                    receivedBy =
                        checkNotNull(receivedBy) {
                            "SETTLEMENT history entry $id is missing receivedBy"
                        },
                    entryDate = entryDate,
                    createdAt = originalCreatedAt,
                    lastModifiedAt = changedAt,
                    lastModifiedBy = changedByParticipant,
                    version = version,
                    deletedAt = if (changeType == ChangeTypeDatabase.DELETED) changedAt else null,
                    deletedBy = deletedBy,
                    recurringSeriesId = recurringSeriesId,
                    recurringOccurrenceDate = recurringOccurrenceDate,
                )
            }
        }
    return TabEntryHistory(
        historyId = id!!,
        changeType = changeType.toChangeType(),
        changedAt = changedAt,
        changedBy = changedByParticipant,
        tabEntry = tabEntry,
    )
}

fun ChangeTypeDatabase.toChangeType(): ChangeType {
    return when (this) {
        ChangeTypeDatabase.CREATED -> ChangeType.CREATED
        ChangeTypeDatabase.UPDATED -> ChangeType.UPDATED
        ChangeTypeDatabase.DELETED -> ChangeType.DELETED
    }
}

fun ChangeType.toChangeTypeDatabase(): ChangeTypeDatabase {
    return when (this) {
        ChangeType.CREATED -> ChangeTypeDatabase.CREATED
        ChangeType.UPDATED -> ChangeTypeDatabase.UPDATED
        ChangeType.DELETED -> ChangeTypeDatabase.DELETED
    }
}

fun EntryTypeDatabase.toEntryType(): EntryType {
    return when (this) {
        EntryTypeDatabase.EXPENSE -> EntryType.EXPENSE
        EntryTypeDatabase.INCOME -> EntryType.INCOME
        EntryTypeDatabase.SETTLEMENT -> EntryType.SETTLEMENT
    }
}

fun EntryType.toEntryTypeDatabase(): EntryTypeDatabase {
    return when (this) {
        EntryType.EXPENSE -> EntryTypeDatabase.EXPENSE
        EntryType.INCOME -> EntryTypeDatabase.INCOME
        EntryType.SETTLEMENT -> EntryTypeDatabase.SETTLEMENT
    }
}
