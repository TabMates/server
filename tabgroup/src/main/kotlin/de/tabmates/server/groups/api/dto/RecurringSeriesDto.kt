package de.tabmates.server.groups.api.dto

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.RecurringTemplateSplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/** Outgoing view of a recurring schedule: its identity, its state, and its current template. */
data class RecurringSeriesDto(
    val id: RecurringSeriesId,
    val groupId: GroupId,
    val entryType: EntryTypeDto,
    val isActive: Boolean,
    /**
     * The template names someone who has left the group, so nothing is being generated until a
     * member edits it. Clients should surface this — it is the only state that needs a human.
     */
    val needsAttention: Boolean,
    val createdAt: Instant,
    val createdBy: GroupParticipantDto,
    val updatedAt: Instant,
    val rule: RecurringRuleDto,
    /**
     * Occurrences a member skipped, ascending.
     *
     * Every client renders a due-but-unwritten occurrence as a placeholder, so without this a skip
     * made on one device becomes a placeholder that never resolves on all the others — no entry is
     * ever written for it, and it sits in the list and in everyone's balance indefinitely.
     *
     * Deliberately the complete set, not just future dates: a skipped slot is still consumed, so a
     * client that cannot see the past ones projects a [RecurringEndDto.Count] series past its real
     * end. A pruned old skip and a slot that was never skipped are indistinguishable here.
     */
    val skippedOccurrenceDates: List<LocalDate>,
)

data class RecurringRuleDto(
    val id: RecurringRuleId,
    val title: String,
    val description: String,
    val amount: BigDecimal,
    val currency: Currency,
    val exchangeRate: BigDecimal?,
    val paidBy: GroupParticipantDto,
    /** Set for `SETTLEMENT` schedules only. */
    val receivedBy: GroupParticipantDto?,
    /** Empty for `SETTLEMENT` schedules. */
    val splits: List<RecurringTemplateSplitDto>,
    val frequency: RecurrenceFrequency,
    val interval: Int,
    /**
     * The first occurrence, and the anchor every later one is measured from. A monthly schedule
     * anchored on the 31st clamps to the last day of shorter months and then returns to the 31st.
     */
    val startDate: LocalDate,
    val end: RecurringEndDto,
)

data class RecurringTemplateSplitDto(
    val id: RecurringTemplateSplitId?,
    val participantId: UserId,
    val participant: GroupParticipantDto?,
    val split: SplitDto,
    val resolvedAmount: BigDecimal,
)

/**
 * How a schedule stops.
 *
 * A sealed shape on the wire, two nullable columns underneath. The wire is where the mutual
 * exclusion is worth making unrepresentable; the schema keeps it a `CHECK` constraint so the columns
 * stay indexable and comparable.
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "type",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = RecurringEndDto.Never::class, name = "NEVER"),
    JsonSubTypes.Type(value = RecurringEndDto.Until::class, name = "UNTIL"),
    JsonSubTypes.Type(value = RecurringEndDto.Count::class, name = "COUNT"),
)
sealed class RecurringEndDto {
    data object Never : RecurringEndDto()

    /** Inclusive: an occurrence landing exactly on [date] is still produced. */
    data class Until(val date: LocalDate) : RecurringEndDto()

    /** Total occurrences, counting ones a skip left empty. */
    data class Count(val count: Int) : RecurringEndDto()
}
