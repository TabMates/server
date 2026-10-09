package de.tabmates.server.groups.api.dto

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.TabEntryId
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/**
 * Outgoing DTO for a tab entry.
 *
 * [entryType] is added automatically as the JSON type discriminator by Jackson.
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "entryType",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = TabEntryDto.Expense::class, name = "EXPENSE"),
    JsonSubTypes.Type(value = TabEntryDto.Income::class, name = "INCOME"),
    JsonSubTypes.Type(value = TabEntryDto.Settlement::class, name = "SETTLEMENT"),
)
sealed class TabEntryDto {
    abstract val id: TabEntryId
    abstract val groupId: GroupId
    abstract val creator: GroupParticipantDto
    abstract val paidBy: GroupParticipantDto
    abstract val title: String
    abstract val description: String
    abstract val amount: BigDecimal
    abstract val currency: Currency

    /**
     * Exchange rate locked in at creation (group default currency per 1 unit of [currency]),
     * or null when no snapshot exists — clients then convert with live rates.
     */
    abstract val exchangeRate: BigDecimal?
    abstract val entryDate: LocalDate
    abstract val createdAt: Instant
    abstract val lastModifiedAt: Instant
    abstract val lastModifiedBy: GroupParticipantDto
    abstract val version: Int
    abstract val deletedAt: Instant?
    abstract val deletedBy: GroupParticipantDto?

    /**
     * The recurring series that produced this entry, and the slot it filled. Both null for a
     * hand-created entry, both set for a generated one.
     *
     * Clients use the pair to replace the placeholder they were rendering for that slot.
     * [recurringOccurrenceDate] is the slot and not [entryDate], which stays editable.
     */
    abstract val recurringSeriesId: RecurringSeriesId?
    abstract val recurringOccurrenceDate: LocalDate?

    val isDeleted: Boolean get() = deletedAt != null

    data class Expense(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipantDto,
        override val paidBy: GroupParticipantDto,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        val splits: List<TabEntrySplitDto>,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipantDto,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipantDto?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntryDto()

    data class Income(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipantDto,
        override val paidBy: GroupParticipantDto,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        val splits: List<TabEntrySplitDto>,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipantDto,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipantDto?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntryDto()

    data class Settlement(
        override val id: TabEntryId,
        override val groupId: GroupId,
        override val creator: GroupParticipantDto,
        override val paidBy: GroupParticipantDto,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        /** The participant who received the money. Always non-null for settlements. */
        val receivedBy: GroupParticipantDto,
        override val entryDate: LocalDate,
        override val createdAt: Instant,
        override val lastModifiedAt: Instant,
        override val lastModifiedBy: GroupParticipantDto,
        override val version: Int,
        override val deletedAt: Instant?,
        override val deletedBy: GroupParticipantDto?,
        override val recurringSeriesId: RecurringSeriesId? = null,
        override val recurringOccurrenceDate: LocalDate? = null,
    ) : TabEntryDto()
}
