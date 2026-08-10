package de.tabmates.server.groups.domain.model

import de.tabmates.server.common.domain.type.UserId
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/**
 * Everything needed to define one revision of a series: what to write, and when to write it.
 *
 * Reuses [TabEntrySplit] for the split list rather than declaring a parallel input type, so a
 * template's splits go through exactly the same validation a hand-created entry's do — including the
 * same rounding tolerance.
 */
data class RecurringTemplate(
    val entryType: EntryType,
    val title: String,
    val description: String,
    val amount: BigDecimal,
    val currency: Currency,
    val exchangeRate: BigDecimal?,
    val paidByUserId: UserId,
    /** Required for `SETTLEMENT`, rejected otherwise. */
    val receivedByUserId: UserId?,
    /** Required for `EXPENSE` and `INCOME`, rejected for `SETTLEMENT`. */
    val splits: List<TabEntrySplit>,
    val frequency: RecurrenceFrequency,
    val interval: Int,
    val startDate: LocalDate,
    val untilDate: LocalDate?,
    val occurrenceCount: Int?,
)
