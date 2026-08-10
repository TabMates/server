package de.tabmates.server.groups.domain.model

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.TabEntrySplitId
import de.tabmates.server.common.domain.type.UserId
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/**
 * Represents a financial entry within a group.
 *
 * Subtypes:
 * - [Expense] – money flows out; carried by [Expense.splits].
 * - [Income]  – money flows in (refund, cashback …); carried by [Income.splits].
 * - [Settlement] – direct transfer between two participants; carried by [Settlement.receivedBy].
 */
sealed class TabEntry {
    abstract val id: TabEntryId
    abstract val groupId: GroupId
    abstract val creator: GroupParticipant
    abstract val paidBy: GroupParticipant
    abstract val title: String
    abstract val description: String
    abstract val amount: BigDecimal
    abstract val currency: Currency

    /**
     * Exchange rate locked in when the entry was created (or its currency last changed):
     * units of the group's default currency per 1 unit of [currency]. Captured by the client at
     * save time and stored verbatim. Null when the entry is in the group's own currency, no rate
     * was available at creation, or the row predates the feature — clients fall back to live rates.
     */
    abstract val exchangeRate: BigDecimal?
    abstract val entryType: EntryType
    abstract val entryDate: LocalDate
    abstract val createdAt: Instant
    abstract val lastModifiedAt: Instant
    abstract val lastModifiedBy: GroupParticipant
    abstract val version: Int
    abstract val deletedAt: Instant?
    abstract val deletedBy: GroupParticipant?

    /**
     * The recurring series that produced this entry, and which of its slots it filled. Both null for
     * a hand-created entry, both set for a materialized one.
     *
     * [recurringOccurrenceDate] is the slot, not [entryDate]: a materialized occurrence is an
     * ordinary entry whose date a member may edit, and that edit must not detach it from its series
     * or let the slot be filled a second time. Clients use the pair to replace the placeholder they
     * were rendering for that slot.
     */
    abstract val recurringSeriesId: RecurringSeriesId?
    abstract val recurringOccurrenceDate: LocalDate?

    val isDeleted: Boolean get() = deletedAt != null

    val isRecurring: Boolean get() = recurringSeriesId != null

    /**
     * A regular expense: money flows out of the group.
     * [paidBy] covered the cost; [splits] define what each participant owes.
     */
    data class Expense(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipant,
        override val paidBy: GroupParticipant,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        val splits: List<TabEntrySplit>,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipant,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipant?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntry() {
        override val entryType: EntryType = EntryType.EXPENSE
    }

    /**
     * An income event: money flows into the group (e.g. refund, reimbursement, cashback).
     * [paidBy] collected the money on behalf of the group; [splits] redistribute it to participants.
     */
    data class Income(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipant,
        override val paidBy: GroupParticipant,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        val splits: List<TabEntrySplit>,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipant,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipant?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntry() {
        override val entryType: EntryType = EntryType.INCOME
    }

    /**
     * A direct payment from one participant to another to settle outstanding debts.
     * [paidBy] sent the money; [receivedBy] received it.
     * Balance calculation is entirely the client's responsibility.
     */
    data class Settlement(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipant,
        override val paidBy: GroupParticipant,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        val receivedBy: GroupParticipant,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipant,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipant?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntry() {
        override val entryType: EntryType = EntryType.SETTLEMENT
    }
}

/**
 * Defines how an expense is split among participants.
 * Each subtype carries its associated value, making the relationship explicit and type-safe.
 */
sealed class Split {
    /**
     * Split equally among all participants.
     * Each participant pays totalAmount / numberOfParticipants.
     */
    data object Equal : Split()

    /**
     * Each participant pays an exact amount.
     * Sum of all exact amounts should equal the total expense amount.
     * @param amount the exact amount this participant owes
     */
    data class ExactAmount(val amount: BigDecimal) : Split()

    /**
     * Each participant pays a percentage of the total.
     * Sum of all percentages should equal 100.
     * @param percentage the percentage (0-100) this participant pays
     */
    data class Percentage(val percentage: BigDecimal) : Split()

    /**
     * Split by shares/parts (e.g., 2 shares vs 1 share means 2/3 vs 1/3).
     * Each participant pays (theirShares / totalShares) * totalAmount.
     * @param shares the number of shares for this participant
     */
    data class Shares(val shares: BigDecimal) : Split()
}

/**
 * Represents a single participant's share in an expense split.
 */
data class TabEntrySplit(
    val id: TabEntrySplitId? = null,
    val participantId: UserId,
    val participant: GroupParticipant?,
    val split: Split,
    val resolvedAmount: BigDecimal,
)

/**
 * Discriminates between the directions money can flow within a group.
 */
enum class EntryType {
    /**
     * A regular expense: money flows out of the group.
     * [TabEntry.Income.paidBy] covered the cost;
     * [TabEntry.Income.splits] define what each participant owes.
     */
    EXPENSE,

    /**
     * An income event: money flows into the group (e.g. refund, reimbursement, cashback).
     * [TabEntry.Income.paidBy] is the person who collected/received the money on behalf of the group;
     * [TabEntry.Income.splits] define how the incoming amount is redistributed to participants.
     */
    INCOME,

    /**
     * A direct payment from one participant to another to settle outstanding debts.
     * [TabEntry.Settlement.paidBy] is the participant who sent the money;
     * [TabEntry.Settlement.receivedBy] is the participant who received it.
     */
    SETTLEMENT,
}
