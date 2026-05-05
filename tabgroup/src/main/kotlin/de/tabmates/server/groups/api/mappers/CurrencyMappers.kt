package de.tabmates.server.groups.api.mappers

import de.tabmates.server.groups.api.dto.CurrencyDto
import de.tabmates.server.groups.api.dto.CurrencyRatesDto
import de.tabmates.server.groups.domain.model.Currency
import de.tabmates.server.groups.domain.model.CurrencyRates

fun Currency.toDto(): CurrencyDto =
    CurrencyDto(
        code = code,
        name = name,
        namePlural = namePlural,
        symbol = symbol,
        symbolNative = symbolNative,
        decimalDigits = decimalDigits,
        rounding = rounding,
        type = type,
        countries = countries,
    )

fun CurrencyRates.toDto(): CurrencyRatesDto =
    CurrencyRatesDto(
        lastUpdatedAt = lastUpdatedAt,
        rates = rates,
    )
