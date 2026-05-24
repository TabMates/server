package de.tabmates.server.groups.api.dto

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.math.BigDecimal

/**
 * JSON-discriminated polymorphic type. The `type` property selects the variant on the wire,
 * e.g. `{"type":"EXACT_AMOUNT","amount":12.50}` or `{"type":"EQUAL"}`.
 *
 * Required so Jackson can deserialize `SplitDto` inside [NewTabEntrySplitDto.split] for the
 * WebSocket `NEW_TAB_ENTRY` payload; without it the abstract sealed type can't be instantiated.
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "type",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = SplitDto.Equal::class, name = "EQUAL"),
    JsonSubTypes.Type(value = SplitDto.ExactAmount::class, name = "EXACT_AMOUNT"),
    JsonSubTypes.Type(value = SplitDto.Percentage::class, name = "PERCENTAGE"),
    JsonSubTypes.Type(value = SplitDto.Shares::class, name = "SHARES"),
)
sealed class SplitDto {
    /**
     * Split equally among all participants.
     * Each participant pays totalAmount / numberOfParticipants.
     */
    data object Equal : SplitDto()

    /**
     * Each participant pays an exact amount.
     * Sum of all exact amounts should equal the total expense amount.
     * @param amount the exact amount this participant owes
     */
    data class ExactAmount(val amount: BigDecimal) : SplitDto()

    /**
     * Each participant pays a percentage of the total.
     * Sum of all percentages should equal 100.
     * @param percentage the percentage (0-100) this participant pays
     */
    data class Percentage(val percentage: BigDecimal) : SplitDto()

    /**
     * Split by shares/parts (e.g., 2 shares vs 1 share means 2/3 vs 1/3).
     * Each participant pays (theirShares / totalShares) * totalAmount.
     * @param shares the number of shares for this participant
     */
    data class Shares(val shares: BigDecimal) : SplitDto()
}
