package de.tabmates.server.groups.infra.api.dto

internal data class CurrencyApiResponse(
    val data: Map<String, CurrencyApiEntry>,
)

internal data class CurrencyApiEntry(
    val symbol: String,
    val name: String,
    val symbolNative: String,
    val decimalDigits: Int,
    val rounding: Int,
    val code: String,
    val namePlural: String,
    val type: String,
    val countries: List<String>,
)
