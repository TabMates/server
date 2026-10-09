package de.tabmates.server.groups.infra.config

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

/**
 * Policy for recurring entries and the sweep that materializes them.
 *
 * [enabled] is on by default and remains a kill switch: turning it off stops generation and refuses
 * the mutating endpoints, without touching entries already written.
 */
@Configuration
@ConfigurationProperties(prefix = "tabmates.recurring-entries")
data class RecurringEntriesConfig(
    /** Kill switch. Off means the sweep returns immediately and series cannot be created or edited. */
    var enabled: Boolean = true,
    /**
     * How many active series one member may own at a time, across every group they are in.
     *
     * A series is a standing instruction to write into other people's shared ledgers, so it is worth
     * bounding: without a cap a single account can queue unbounded recurring writes into every group
     * it belongs to. Ending a series frees its slot immediately.
     */
    var maxActiveSeriesPerUser: Int = 10,
    /**
     * Series loaded per page. A page bound, **not** a limit on how much one run does — the sweep
     * pages until it runs out of candidates, otherwise the same first page would be swept every
     * time and everything behind it would starve.
     */
    var batchSize: Int = 100,
    /**
     * Most occurrences one series may produce in a single run. Only reachable after a long stretch
     * with the feature disabled — series cannot start in the past, so a healthy sweep normally has
     * at most one occurrence to write per series.
     */
    var capOccurrences: Int = 200,
    /**
     * How far past its resume point one run will walk. Bounds a monthly or yearly series that sat
     * dormant for years, where [capOccurrences] alone would still let a single run cover decades.
     */
    var capMonths: Long = 24,
) {
    /**
     * Fails startup on values the sweep would otherwise act on silently. None of these produce an
     * error at runtime — just the wrong number of entries written into people's shared ledgers.
     */
    @PostConstruct
    fun validate() {
        // At or below zero the generator's cap check trips on the very first candidate date, so
        // every series reports "more due" forever and never writes anything.
        if (capOccurrences <= 0) {
            throw IllegalStateException(
                "tabmates.recurring-entries.cap-occurrences must be > 0 (was $capOccurrences); " +
                    "at or below zero no occurrence is ever materialized.",
            )
        }

        // The window is measured forward from a run's resume point. Non-positive puts the window
        // end at or before the first due date, which stalls the series the same way.
        if (capMonths <= 0) {
            throw IllegalStateException(
                "tabmates.recurring-entries.cap-months must be > 0 (was $capMonths); " +
                    "at or below zero the catch-up window closes before the first due date.",
            )
        }

        if (batchSize <= 0) {
            throw IllegalStateException(
                "tabmates.recurring-entries.batch-size must be > 0 (was $batchSize)",
            )
        }

        // At zero nobody could create a series at all, which reads as the feature being broken
        // rather than disabled — `enabled: false` is how you turn it off.
        if (maxActiveSeriesPerUser <= 0) {
            throw IllegalStateException(
                "tabmates.recurring-entries.max-active-series-per-user must be > 0 (was " +
                    "$maxActiveSeriesPerUser); use enabled: false to switch the feature off.",
            )
        }
    }
}
