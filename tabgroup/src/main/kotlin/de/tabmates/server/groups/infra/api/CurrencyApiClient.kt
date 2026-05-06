package de.tabmates.server.groups.infra.api

import de.tabmates.server.groups.domain.model.Currency
import de.tabmates.server.groups.domain.model.CurrencyRates
import de.tabmates.server.groups.infra.api.dto.CurrencyApiResponse
import de.tabmates.server.groups.infra.api.dto.CurrencyRatesApiResponse
import de.tabmates.server.groups.infra.config.CurrencyRestClientConfig.Companion.CURRENCY_API_JSON_MAPPER
import de.tabmates.server.groups.infra.config.CurrencyRestClientConfig.Companion.CURRENCY_API_REST_CLIENT
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue

@Component
class CurrencyApiClient(
    @Qualifier(CURRENCY_API_REST_CLIENT) private val restClient: RestClient,
    @Qualifier(CURRENCY_API_JSON_MAPPER) private val jsonMapper: JsonMapper,
) {
    fun fetchCurrencies(): List<Currency> {
        val raw =
            restClient
                .get()
                .uri("/v3/currencies")
                .retrieve()
                .body(String::class.java)
                ?: error("Empty response from currencies endpoint")

        val parsed = jsonMapper.readValue<CurrencyApiResponse>(raw)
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
        val raw =
            restClient
                .get()
                .uri("/v3/latest")
                .retrieve()
                .body(String::class.java)
                ?: error("Empty response from rates endpoint")

        val parsed = jsonMapper.readValue<CurrencyRatesApiResponse>(raw)
        return CurrencyRates(
            lastUpdatedAt = parsed.meta.lastUpdatedAt,
            rates = parsed.data.mapValues { (_, entry) -> entry.value },
        )
    }
}
