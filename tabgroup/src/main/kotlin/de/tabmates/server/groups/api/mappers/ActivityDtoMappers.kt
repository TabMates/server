package de.tabmates.server.groups.api.mappers

import de.tabmates.server.groups.api.dto.ActivityChangeDto
import de.tabmates.server.groups.api.dto.ActivityChangeFieldDto
import de.tabmates.server.groups.api.dto.ActivityEventDto
import de.tabmates.server.groups.api.dto.ActivityTypeDto
import de.tabmates.server.groups.api.dto.EntryTypeDto
import de.tabmates.server.groups.infra.database.entities.GroupActivityChangeEntity
import de.tabmates.server.groups.infra.database.entities.GroupActivityEntity
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase

/**
 * [changes] is passed in rather than read off the entity: the feed loads a whole page's changes in
 * one query to avoid an N+1, and a write site knows its own diff without a round trip.
 */
fun GroupActivityEntity.toActivityEventDto(
    changes: List<GroupActivityChangeEntity> = emptyList(),
): ActivityEventDto =
    ActivityEventDto(
        id = id!!,
        // Non-null by the time anything maps a row: BIGSERIAL assigns it on insert and
        // GroupActivityService flushes before it hands the entity on.
        seq = seq!!,
        groupId = groupId,
        occurredAt = occurredAt,
        actorUserId = actorUserId,
        type = type.toActivityTypeDto(),
        tabEntryId = tabEntryId,
        entryType = entryType?.toEntryTypeDto(),
        entryTitle = entryTitle,
        amount = amount,
        currencyCode = currency,
        targetUserId = targetUserId,
        targetUsername = targetUsername,
        entryVersion = entryVersion,
        changes = changes.map { it.toActivityChangeDto() },
    )

fun GroupActivityChangeEntity.toActivityChangeDto(): ActivityChangeDto =
    ActivityChangeDto(
        field = field.toActivityChangeFieldDto(),
        oldValue = oldValue,
        newValue = newValue,
    )

/**
 * Exhaustive rather than name-based, in all three mappers below: a constant added to the
 * persistence enum then fails to compile until someone decides whether it belongs on the wire.
 */
fun ActivityType.toActivityTypeDto(): ActivityTypeDto =
    when (this) {
        ActivityType.ENTRY_CREATED -> ActivityTypeDto.ENTRY_CREATED
        ActivityType.ENTRY_UPDATED -> ActivityTypeDto.ENTRY_UPDATED
        ActivityType.ENTRY_DELETED -> ActivityTypeDto.ENTRY_DELETED
        ActivityType.MEMBER_JOINED -> ActivityTypeDto.MEMBER_JOINED
        ActivityType.MEMBER_LEFT -> ActivityTypeDto.MEMBER_LEFT
        ActivityType.MEMBER_REMOVED -> ActivityTypeDto.MEMBER_REMOVED
        ActivityType.GROUP_CREATED -> ActivityTypeDto.GROUP_CREATED
        ActivityType.GROUP_UPDATED -> ActivityTypeDto.GROUP_UPDATED
    }

fun ActivityChangeField.toActivityChangeFieldDto(): ActivityChangeFieldDto =
    when (this) {
        ActivityChangeField.TITLE -> ActivityChangeFieldDto.TITLE
        ActivityChangeField.DESCRIPTION -> ActivityChangeFieldDto.DESCRIPTION
        ActivityChangeField.AMOUNT -> ActivityChangeFieldDto.AMOUNT
        ActivityChangeField.CURRENCY -> ActivityChangeFieldDto.CURRENCY
        ActivityChangeField.EXCHANGE_RATE -> ActivityChangeFieldDto.EXCHANGE_RATE
        ActivityChangeField.ENTRY_DATE -> ActivityChangeFieldDto.ENTRY_DATE
        ActivityChangeField.PAID_BY -> ActivityChangeFieldDto.PAID_BY
        ActivityChangeField.RECEIVED_BY -> ActivityChangeFieldDto.RECEIVED_BY
        ActivityChangeField.SPLITS -> ActivityChangeFieldDto.SPLITS
        ActivityChangeField.DEFAULT_CURRENCY -> ActivityChangeFieldDto.DEFAULT_CURRENCY
    }

fun EntryTypeDatabase.toEntryTypeDto(): EntryTypeDto =
    when (this) {
        EntryTypeDatabase.EXPENSE -> EntryTypeDto.EXPENSE
        EntryTypeDatabase.INCOME -> EntryTypeDto.INCOME
        EntryTypeDatabase.SETTLEMENT -> EntryTypeDto.SETTLEMENT
    }
