package de.tabmates.server.groups.api.dto

import java.math.BigDecimal
import java.time.Instant

data class CurrencyRatesDto(
    val lastUpdatedAt: Instant,
    val rates: Map<String, BigDecimal>,
)
