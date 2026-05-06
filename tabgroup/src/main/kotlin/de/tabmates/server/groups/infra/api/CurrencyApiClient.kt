package de.tabmates.server.groups.infra.api

import de.tabmates.server.groups.domain.model.Currency
import de.tabmates.server.groups.domain.model.CurrencyRates
import de.tabmates.server.groups.infra.api.dto.CurrencyApiResponse
import de.tabmates.server.groups.infra.api.dto.CurrencyRatesApiResponse
import de.tabmates.server.groups.infra.config.CurrencyRestClientConfig.Companion.CURRENCY_API_REST_CLIENT
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

@Component
class CurrencyApiClient(
    @Qualifier(CURRENCY_API_REST_CLIENT) private val restClient: RestClient,
) {
    fun fetchCurrencies(): List<Currency> {
        val parsed =
            restClient
                .get()
                .uri("/v3/currencies")
                .retrieve()
                .body(CurrencyApiResponse::class.java)
                ?: error("Empty response from currencies endpoint")

        return parsed.data.values.map { entry ->
            Currency(
                code = entry.code,
                name = entry.name,
                namePlural = entry.namePlural,
                symbol = entry.symbol,
                symbolNative = entry.symbolNative,
                decimalDigits = entry.decimalDigits,
                rounding = entry.rounding,
                type = entry.type,
                countries = entry.countries,
            )
        }
    }

    fun fetchRates(): CurrencyRates {
        val parsed =
            restClient
                .get()
                .uri("/v3/latest")
                .retrieve()
                .body(CurrencyRatesApiResponse::class.java)
                ?: error("Empty response from rates endpoint")

        return CurrencyRates(
            lastUpdatedAt = parsed.meta.lastUpdatedAt,
            rates = parsed.data.mapValues { (_, entry) -> entry.value },
        )
    }
}
