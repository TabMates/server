package de.tabmates.server.groups.service.recurrence

import de.tabmates.server.groups.domain.recurrence.ExchangeRateResolver
import de.tabmates.server.groups.service.CurrencyService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Currency

/**
 * Resolves rates from the daily-cached latest quote, ignoring the requested date.
 *
 * `CurrencyApiClient` only calls `/v3/latest`, so there is no historical quote to ask for. In
 * practice this is very close to right: a series cannot start in the past and the sweep runs every couple of hours,
 * so an occurrence is normally written within a day of its own date. It drifts only for a series
 * whose materialization was held back for a long time, where a backfilled occurrence gets today's
 * rate instead of its own — a known limitation, and the reason [ExchangeRateResolver] takes a date
 * this class throws away.
 */
@Component
class LatestExchangeRateResolver(
    private val currencyService: CurrencyService,
) : ExchangeRateResolver {
    private val logger = LoggerFactory.getLogger(LatestExchangeRateResolver::class.java)

    override fun resolve(
        from: Currency,
        to: Currency,
        date: LocalDate,
        fallback: BigDecimal?,
    ): BigDecimal? {
        if (from == to) return null

        // Exception rather than runCatching, which catches Throwable: an OutOfMemoryError here is
        // not something to answer with a fallback rate and carry on from.
        return try {
            val rates = currencyService.getRates().rates
            // Quotes are all relative to one base, so a cross rate is the ratio of the two.
            val fromRate = requireNotNull(rates[from.currencyCode]) { "no rate for ${from.currencyCode}" }
            val toRate = requireNotNull(rates[to.currencyCode]) { "no rate for ${to.currencyCode}" }
            require(fromRate.signum() != 0) { "zero rate for ${from.currencyCode}" }
            toRate.divide(fromRate, RATE_SCALE, RoundingMode.HALF_UP)
        } catch (error: Exception) {
            // Never fatal: a materialization run must not depend on a third-party API being up.
            logger.warn(
                "Falling back to the template rate for {}->{} on {}: {}",
                from.currencyCode,
                to.currencyCode,
                date,
                error.message,
            )
            fallback
        }
    }

    private companion object {
        // Matches the scale of tab_entries.exchange_rate; cross rates like JPY->EUR need the digits.
        const val RATE_SCALE = 8
    }
}
