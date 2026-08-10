package de.tabmates.server.groups.domain.recurrence

import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/**
 * Supplies the exchange rate to lock into an occurrence as it is materialized.
 *
 * A hand-created entry gets its rate from the client, which knows what the user saw at the moment
 * they saved. A generated one has no client in the loop, so the server has to decide — and this is
 * the seam where that decision lives.
 *
 * [date] is part of the contract even though the only implementation today ignores it: the currency
 * API this project uses exposes latest rates only, so "the rate on the occurrence date" currently
 * means "the rate when the occurrence was written". Passing the date anyway means swapping in a
 * historical source later is one new class and no call-site churn.
 */
fun interface ExchangeRateResolver {
    /**
     * Units of [to] per 1 unit of [from] on [date], or null when the currencies match and no rate
     * needs storing.
     *
     * Must never throw and never block indefinitely: it is called inside the transaction that writes
     * the occurrence, so a currency-API outage has to degrade to [fallback] rather than fail a sweep.
     */
    fun resolve(
        from: Currency,
        to: Currency,
        date: LocalDate,
        fallback: BigDecimal?,
    ): BigDecimal?
}
