package de.tabmates.server.groups.api.mappers

import de.tabmates.server.groups.api.dto.EntryTypeDto
import de.tabmates.server.groups.api.dto.RecurringEndDto
import de.tabmates.server.groups.api.dto.RecurringRuleDto
import de.tabmates.server.groups.api.dto.RecurringSeriesDto
import de.tabmates.server.groups.api.dto.RecurringTemplateDto
import de.tabmates.server.groups.api.dto.RecurringTemplateSplitDto
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.RecurringRule
import de.tabmates.server.groups.domain.model.RecurringSeries
import de.tabmates.server.groups.domain.model.RecurringTemplate
import de.tabmates.server.groups.domain.model.RecurringTemplateSplit

fun RecurringSeries.toRecurringSeriesDto(): RecurringSeriesDto =
    RecurringSeriesDto(
        id = id,
        groupId = groupId,
        entryType = entryType.toEntryTypeDto(),
        isActive = isActive,
        needsAttention = needsAttention,
        createdAt = createdAt,
        createdBy = createdBy.toGroupParticipantDto(),
        updatedAt = updatedAt,
        rule = currentRule.toRecurringRuleDto(),
        skippedOccurrenceDates = skippedOccurrenceDates,
    )

fun RecurringRule.toRecurringRuleDto(): RecurringRuleDto =
    RecurringRuleDto(
        id = id,
        title = title,
        description = description,
        amount = amount,
        currency = currency,
        exchangeRate = exchangeRate,
        paidBy = paidBy.toGroupParticipantDto(),
        receivedBy = receivedBy?.toGroupParticipantDto(),
        splits = splits.map { it.toRecurringTemplateSplitDto() },
        frequency = frequency,
        interval = interval,
        startDate = startDate,
        end =
            when {
                untilDate != null -> RecurringEndDto.Until(untilDate)
                occurrenceCount != null -> RecurringEndDto.Count(occurrenceCount)
                else -> RecurringEndDto.Never
            },
    )

fun RecurringTemplateSplit.toRecurringTemplateSplitDto(): RecurringTemplateSplitDto =
    RecurringTemplateSplitDto(
        id = id,
        participantId = participantId,
        participant = participant?.toGroupParticipantDto(),
        split = split.toSplitDto(),
        resolvedAmount = resolvedAmount,
    )

/**
 * Flattens the wire's sealed end condition back into the two nullable fields the domain and schema
 * carry. The mutual exclusion the sealed type made unrepresentable is a `CHECK` constraint below.
 */
fun RecurringTemplateDto.toRecurringTemplate(): RecurringTemplate {
    val untilDate = (end as? RecurringEndDto.Until)?.date
    val occurrenceCount = (end as? RecurringEndDto.Count)?.count

    return when (this) {
        is RecurringTemplateDto.Expense -> {
            RecurringTemplate(
                entryType = EntryType.EXPENSE,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                paidByUserId = paidByUserId,
                receivedByUserId = null,
                splits = splits.map { it.toTabEntry() },
                frequency = frequency,
                interval = interval,
                startDate = startDate,
                untilDate = untilDate,
                occurrenceCount = occurrenceCount,
            )
        }

        is RecurringTemplateDto.Income -> {
            RecurringTemplate(
                entryType = EntryType.INCOME,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                paidByUserId = paidByUserId,
                receivedByUserId = null,
                splits = splits.map { it.toTabEntry() },
                frequency = frequency,
                interval = interval,
                startDate = startDate,
                untilDate = untilDate,
                occurrenceCount = occurrenceCount,
            )
        }

        is RecurringTemplateDto.Settlement -> {
            RecurringTemplate(
                entryType = EntryType.SETTLEMENT,
                title = title,
                description = description,
                amount = amount,
                currency = currency,
                exchangeRate = exchangeRate,
                paidByUserId = paidByUserId,
                receivedByUserId = receivedByUserId,
                splits = emptyList(),
                frequency = frequency,
                interval = interval,
                startDate = startDate,
                untilDate = untilDate,
                occurrenceCount = occurrenceCount,
            )
        }
    }
}

fun EntryType.toEntryTypeDto(): EntryTypeDto =
    when (this) {
        EntryType.EXPENSE -> EntryTypeDto.EXPENSE
        EntryType.INCOME -> EntryTypeDto.INCOME
        EntryType.SETTLEMENT -> EntryTypeDto.SETTLEMENT
    }
