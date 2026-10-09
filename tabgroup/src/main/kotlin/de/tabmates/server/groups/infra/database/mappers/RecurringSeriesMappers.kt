package de.tabmates.server.groups.infra.database.mappers

import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import de.tabmates.server.groups.domain.model.RecurringRule
import de.tabmates.server.groups.domain.model.RecurringSeries
import de.tabmates.server.groups.domain.model.RecurringTemplateSplit
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.RecurringSeriesEntity
import de.tabmates.server.groups.infra.database.entities.RecurringTemplateSplitEntity
import de.tabmates.server.groups.infra.database.entities.types.RecurrenceFrequencyDatabase
import java.time.LocalDate

/**
 * The current rule is passed in rather than navigated to, because a series deliberately owns no
 * `@OneToMany` back to its revisions: materialization and every read path want exactly one of them,
 * and a collection here would load the whole frozen chain on every fetch.
 *
 * [skippedOccurrenceDates] is passed in for the same reason, and has no default on purpose: every
 * path that hands a series to a client has to answer for its skips, and a missing argument should
 * be a compile error rather than a payload that quietly claims nothing was ever skipped.
 */
fun RecurringSeriesEntity.toRecurringSeries(
    currentRule: RecurringRuleEntity,
    skippedOccurrenceDates: List<LocalDate>,
): RecurringSeries {
    return RecurringSeries(
        id = id!!,
        groupId = groupId,
        entryType = entryType.toEntryType(),
        isActive = isActive,
        needsAttention = needsAttention,
        createdAt = createdAt,
        createdBy = createdBy.toGroupParticipant(),
        updatedAt = updatedAt,
        currentRule = currentRule.toRecurringRule(),
        skippedOccurrenceDates = skippedOccurrenceDates,
    )
}

fun RecurringRuleEntity.toRecurringRule(): RecurringRule {
    return RecurringRule(
        id = id!!,
        seriesId = seriesId,
        sequenceNo = sequenceNo,
        title = title,
        description = description,
        amount = amount,
        currency = currency,
        exchangeRate = exchangeRate,
        paidBy = paidBy.toGroupParticipant(),
        receivedBy = receivedBy?.toGroupParticipant(),
        splits = templateSplits.map { it.toRecurringTemplateSplit() },
        frequency = freq.toRecurrenceFrequency(),
        interval = intervalCount,
        startDate = startDate,
        untilDate = untilDate,
        occurrenceCount = occurrenceCount,
        materializedSlotCount = materializedSlotCount,
        createdAt = createdAt,
    )
}

fun RecurringTemplateSplitEntity.toRecurringTemplateSplit(): RecurringTemplateSplit {
    return RecurringTemplateSplit(
        id = id!!,
        participantId = participantId,
        participant = participant?.toGroupParticipant(),
        split = splitType.toSplit(value),
        resolvedAmount = resolvedAmount,
    )
}

fun RecurrenceFrequencyDatabase.toRecurrenceFrequency(): RecurrenceFrequency {
    return when (this) {
        RecurrenceFrequencyDatabase.DAILY -> RecurrenceFrequency.DAILY
        RecurrenceFrequencyDatabase.WEEKLY -> RecurrenceFrequency.WEEKLY
        RecurrenceFrequencyDatabase.MONTHLY -> RecurrenceFrequency.MONTHLY
        RecurrenceFrequencyDatabase.YEARLY -> RecurrenceFrequency.YEARLY
    }
}

fun RecurrenceFrequency.toRecurrenceFrequencyDatabase(): RecurrenceFrequencyDatabase {
    return when (this) {
        RecurrenceFrequency.DAILY -> RecurrenceFrequencyDatabase.DAILY
        RecurrenceFrequency.WEEKLY -> RecurrenceFrequencyDatabase.WEEKLY
        RecurrenceFrequency.MONTHLY -> RecurrenceFrequencyDatabase.MONTHLY
        RecurrenceFrequency.YEARLY -> RecurrenceFrequencyDatabase.YEARLY
    }
}
