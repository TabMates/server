package de.tabmates.server.groups.domain.model

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.RecurringTemplateSplitId
import de.tabmates.server.common.domain.type.UserId
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/**
 * A repeating [TabEntry]: a stored template plus a repetition rule that a periodic sweep turns into
 * ordinary entries.
 *
 * The series is the stable identity. Its template lives in [currentRule], which is replaced — not
 * mutated — whenever someone edits the schedule "from date X onwards", so that occurrences already
 * written, dates already skipped, and the resume cursor all survive the edit untouched.
 */
data class RecurringSeries(
    val id: RecurringSeriesId,
    val groupId: GroupId,
    val entryType: EntryType,
    /**
     * False once the series has ended, either because a member ended it or because the rule reached
     * its own `until`/`count` limit. Ending a series never touches entries it already produced.
     */
    val isActive: Boolean,
    /**
     * The template is broken and a human must fix it: a payer or split participant is no longer a
     * member of the group, so materializing would attribute money to a non-member. Materialization
     * skips the series until a "this and future" edit repairs the template.
     *
     * Deliberately not set by hitting the per-run cap — [RecurringRule.materializedSlotCount] alone
     * lets the next run continue from where the last one stopped.
     */
    val needsAttention: Boolean,
    val createdAt: Instant,
    val createdBy: GroupParticipant,
    val updatedAt: Instant,
    val currentRule: RecurringRule,
    /**
     * Dates a member skipped, ascending. Survives an edit, because a skip points at the series
     * rather than at the revision that happened to be current when it was made.
     *
     * The complete set, past dates included: a skipped slot is still consumed, so a reader that
     * cannot see the old ones miscounts a [RecurringRule.occurrenceCount] series.
     */
    val skippedOccurrenceDates: List<LocalDate>,
)

/**
 * One revision of a series' template and schedule.
 *
 * Revisions form an append-only chain ordered by [sequenceNo]; materialization only ever reads the
 * latest one. Superseded revisions are frozen history — they are never revisited, so backlog left
 * un-materialized on a revision that is then replaced is deliberately abandoned rather than replayed
 * under a template the user has already moved on from.
 */
data class RecurringRule(
    val id: RecurringRuleId,
    val seriesId: RecurringSeriesId,
    val sequenceNo: Int,
    val title: String,
    val description: String,
    val amount: BigDecimal,
    val currency: Currency,
    /**
     * Fallback rate only. Each occurrence resolves its own rate when it is materialized; this is
     * what that falls back to when the lookup fails, so a sweep never blocks on the currency API.
     */
    val exchangeRate: BigDecimal?,
    val paidBy: GroupParticipant,
    /** Set for `SETTLEMENT` series only, mirroring [TabEntry.Settlement.receivedBy]. */
    val receivedBy: GroupParticipant?,
    /** Empty for `SETTLEMENT` series, which have no splits. */
    val splits: List<RecurringTemplateSplit>,
    val frequency: RecurrenceFrequency,
    /** Repeat every N periods of [frequency]; 1 means every period. Always positive. */
    val interval: Int,
    /**
     * The first occurrence, and the anchor every later occurrence date is computed from. Never in
     * the past — a series cannot backfill history.
     */
    val startDate: LocalDate,
    /** Inclusive last date the series may produce. Mutually exclusive with [occurrenceCount]. */
    val untilDate: LocalDate?,
    /**
     * Total number of occurrences the rule may produce, counting skipped ones. Mutually exclusive
     * with [untilDate]. Both null means the series never ends on its own.
     */
    val occurrenceCount: Int?,
    /**
     * Resume cursor: how many slots have been consumed, counting those skipped by an exception. A
     * slot index rather than a date, so "a skipped occurrence still uses up one of the rule's N" and
     * resuming after a capped run are both plain integer arithmetic.
     */
    val materializedSlotCount: Int,
    val createdAt: Instant,
)

/**
 * A participant's share in a recurring template, copied verbatim into every occurrence the rule
 * produces. Mirrors [TabEntrySplit], and reuses the same [Split] type.
 */
data class RecurringTemplateSplit(
    val id: RecurringTemplateSplitId? = null,
    val participantId: UserId,
    val participant: GroupParticipant?,
    val split: Split,
    val resolvedAmount: BigDecimal,
)

/**
 * How often a series repeats. Deliberately a small closed set rather than an RFC 5545 `RRULE`:
 * combined with [RecurringRule.interval] it covers rent, subscriptions and salaries without pulling
 * in a calendar library or a parser.
 */
enum class RecurrenceFrequency {
    DAILY,
    WEEKLY,

    /**
     * Repeats on the same day of the month as the rule's start date, clamped to the last day of
     * shorter months — a series anchored on the 31st falls on the 30th in April and the 28th or 29th
     * in February, then returns to the 31st.
     */
    MONTHLY,

    /**
     * Repeats on the same month and day as the rule's start date. A series anchored on 29 February
     * falls on the 28th in non-leap years.
     */
    YEARLY,
}
