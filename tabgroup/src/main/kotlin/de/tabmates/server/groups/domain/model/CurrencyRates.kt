package de.tabmates.server.groups.domain.model

import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.math.BigDecimal
import java.time.Instant

@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, property = "@class")
data class CurrencyRates(
    val lastUpdatedAt: Instant,
    val rates: Map<String, BigDecimal>,
)
