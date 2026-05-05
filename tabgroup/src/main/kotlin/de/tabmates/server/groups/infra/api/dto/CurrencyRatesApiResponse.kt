package de.tabmates.server.groups.infra.api.dto

import java.math.BigDecimal
import java.time.Instant

internal data class CurrencyRatesApiResponse(
    val meta: Meta,
    val data: Map<String, RateEntry>,
) {
    internal data class Meta(
        val lastUpdatedAt: Instant,
    )

    internal data class RateEntry(
        val code: String,
        val value: BigDecimal,
    )
}
