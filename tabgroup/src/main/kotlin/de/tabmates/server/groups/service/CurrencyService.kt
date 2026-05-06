package de.tabmates.server.groups.service

import de.tabmates.server.groups.domain.model.Currency
import de.tabmates.server.groups.domain.model.CurrencyRates
import de.tabmates.server.groups.infra.api.CurrencyApiClient
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.annotation.Lazy
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

@Service
class CurrencyService(
    private val currencyApiClient: CurrencyApiClient,
) {
    @Autowired @Lazy
    private lateinit var self: CurrencyService
    private val logger = LoggerFactory.getLogger(CurrencyService::class.java)

    @Cacheable(value = [CURRENCIES_CACHE], key = "'all'", sync = true)
    fun getCurrencies(): List<Currency> = currencyApiClient.fetchCurrencies()

    @Cacheable(value = [CURRENCY_RATES_CACHE], key = "'latest'", sync = true)
    fun getRates(): CurrencyRates = currencyApiClient.fetchRates()

    @CachePut(value = [CURRENCIES_CACHE], key = "'all'")
    fun refreshCurrencies(): List<Currency> = currencyApiClient.fetchCurrencies()

    @CachePut(value = [CURRENCY_RATES_CACHE], key = "'latest'")
    fun refreshRates(): CurrencyRates = currencyApiClient.fetchRates()

    @Scheduled(cron = DAILY_REFRESH_CRON)
    fun scheduledRefresh() {
        runCatching { self.refreshCurrencies() }
            .onFailure { logger.error("Scheduled currencies refresh failed", it) }
        runCatching { self.refreshRates() }
            .onFailure { logger.error("Scheduled currency rates refresh failed", it) }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun warmCacheOnStartup() {
        runCatching { self.getCurrencies() }
            .recoverCatching { self.refreshCurrencies() }
            .onFailure { logger.warn("Startup currencies warm-up failed", it) }
        runCatching { self.getRates() }
            .recoverCatching { self.refreshRates() }
            .onFailure { logger.warn("Startup currency rates warm-up failed", it) }
    }

    companion object {
        const val CURRENCIES_CACHE = "currencies"
        const val CURRENCY_RATES_CACHE = "currencyRates"
        private const val DAILY_REFRESH_CRON = "0 0 4 * * *"
    }
}
