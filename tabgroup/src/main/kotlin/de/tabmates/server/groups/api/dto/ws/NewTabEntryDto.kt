package de.tabmates.server.groups.api.dto.ws

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.TabEntrySplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.dto.SplitDto
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/**
 * Incoming DTO for a new or updated tab entry.
 *
 * The `entryType` JSON property is used as the type discriminator by Jackson.
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "entryType",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = NewTabEntryDto.Expense::class, name = "EXPENSE"),
    JsonSubTypes.Type(value = NewTabEntryDto.Income::class, name = "INCOME"),
    JsonSubTypes.Type(value = NewTabEntryDto.Settlement::class, name = "SETTLEMENT"),
)
sealed class NewTabEntryDto {
    abstract val id: TabEntryId?
    abstract val groupId: GroupId
    abstract val paidByUserId: UserId
    abstract val title: String
    abstract val description: String
    abstract val amount: BigDecimal
    abstract val currency: Currency
    abstract val entryDate: LocalDate

    data class Expense(
        override val id: TabEntryId? = null,
        override val groupId: GroupId,
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        /**
         * Rate the client displayed when the expense was saved (group default currency per
         * 1 unit of [currency]). Optional: older clients omit it, same-currency expenses send null.
         */
        val exchangeRate: BigDecimal? = null,
        override val entryDate: LocalDate,
        val splits: List<NewTabEntrySplitDto>,
    ) : NewTabEntryDto()

    data class Income(
        override val id: TabEntryId? = null,
        override val groupId: GroupId,
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        /** See [Expense.exchangeRate]. */
        val exchangeRate: BigDecimal? = null,
        override val entryDate: LocalDate,
        val splits: List<NewTabEntrySplitDto>,
    ) : NewTabEntryDto()

    data class Settlement(
        override val id: TabEntryId? = null,
        override val groupId: GroupId,
        override val paidByUserId: UserId,
        override val title: String,
        override val description: String,
        override val amount: BigDecimal,
        override val currency: Currency,
        /** See [Expense.exchangeRate]. */
        val exchangeRate: BigDecimal? = null,
        override val entryDate: LocalDate,
        /** The user ID of the participant who received the money. */
        val receivedByUserId: UserId,
    ) : NewTabEntryDto()
}

data class NewTabEntrySplitDto(
    val id: TabEntrySplitId? = null,
    val participantId: UserId,
    val split: SplitDto,
    val resolvedAmount: BigDecimal,
)
