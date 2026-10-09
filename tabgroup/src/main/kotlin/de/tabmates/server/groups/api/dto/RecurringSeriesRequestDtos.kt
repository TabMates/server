package de.tabmates.server.groups.api.dto

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.dto.ws.NewTabEntrySplitDto
import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/**
 * Incoming template for a recurring schedule.
 *
 * Mirrors `NewTabEntryDto`'s shape and discriminator deliberately: the client is describing the same
 * entry it would otherwise create by hand, plus when to repeat it.
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "entryType",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = RecurringTemplateDto.Expense::class, name = "EXPENSE"),
    JsonSubTypes.Type(value = RecurringTemplateDto.Income::class, name = "INCOME"),
    JsonSubTypes.Type(value = RecurringTemplateDto.Settlement::class, name = "SETTLEMENT"),
)
sealed class RecurringTemplateDto {
    abstract val paidByUserId: UserId
    abstract val title: String
    abstract val description: String
    abstract val amount: BigDecimal
    abstract val currency: Currency

    /** Fallback rate only; each occurrence resolves its own when it is written. */
    abstract val exchangeRate: BigDecimal?
    abstract val frequency: RecurrenceFrequency
    abstract val interval: Int
    abstract val startDate: LocalDate
    abstract val end: RecurringEndDto

    data class Expense(
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        override val frequency: RecurrenceFrequency,
        override val interval: Int = 1,
        override val startDate: LocalDate,
        override val end: RecurringEndDto = RecurringEndDto.Never,
        val splits: List<NewTabEntrySplitDto>,
    ) : RecurringTemplateDto()

    data class Income(
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        override val frequency: RecurrenceFrequency,
        override val interval: Int = 1,
        override val startDate: LocalDate,
        override val end: RecurringEndDto = RecurringEndDto.Never,
        val splits: List<NewTabEntrySplitDto>,
    ) : RecurringTemplateDto()

    data class Settlement(
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        override val exchangeRate: BigDecimal? = null,
        override val frequency: RecurrenceFrequency,
        override val interval: Int = 1,
        override val startDate: LocalDate,
        override val end: RecurringEndDto = RecurringEndDto.Never,
        val receivedByUserId: UserId,
    ) : RecurringTemplateDto()
}

data class CreateRecurringSeriesRequestDto(
    val groupId: GroupId,
    /** Optional client-generated id, so a retried create cannot produce a second schedule. */
    val id: RecurringSeriesId? = null,
    val template: RecurringTemplateDto,
)

/**
 * Applies a new template from [effectiveFrom] onwards.
 *
 * [effectiveFrom] must be a date the current schedule actually produces, and must equal the new
 * template's `startDate` — otherwise the edit would silently shift the rhythm to whichever day the
 * edit happened to be made.
 */
data class UpdateRecurringSeriesRequestDto(
    val effectiveFrom: LocalDate,
    val template: RecurringTemplateDto,
)

data class SkipRecurringOccurrenceRequestDto(
    val occurrenceDate: LocalDate,
)
