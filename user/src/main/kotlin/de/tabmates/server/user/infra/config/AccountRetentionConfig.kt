package de.tabmates.server.user.infra.config

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

/**
 * Policy for deleting accounts that have gone dormant.
 *
 * [enabled] defaults to off: this job deletes PII irreversibly, so it has to be turned on
 * deliberately per environment rather than starting the moment the image ships.
 */
@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "tabmates.account-retention")
data class AccountRetentionConfig(
    /** Kill switch. Off means the sweep returns immediately without touching the database. */
    var enabled: Boolean = false,
    /** How long an account may go unused before it is deleted. */
    var inactivityThresholdDays: Long = 730,
    /** How far ahead of deletion registered users are warned. Guests are never warned. */
    var warningLeadTimeDays: Long = 30,
    /**
     * Warnings sent per run. Deliberately well under `tabmates.email.quota.limit`, which is shared
     * with every other transactional email — a large backlog must not starve verification mail.
     */
    var warningBatchSize: Int = 50,
    /** Accounts deleted per run. A backlog drains over several days by design. */
    var deletionBatchSize: Int = 200,
) {
    /**
     * Fails startup on a misconfiguration this job would otherwise act on silently. Both cutoffs are
     * derived arithmetic over these numbers, and neither bad value produces an error at runtime —
     * just the wrong set of accounts, mailed or deleted.
     */
    @PostConstruct
    fun validate() {
        // deleteCutoff = now - threshold. At zero that is `now`, and every account that has ever
        // existed matches "last signed in before now" — the sweep would delete the entire user
        // table, deletionBatchSize rows a night.
        if (inactivityThresholdDays <= 0) {
            throw IllegalStateException(
                "tabmates.account-retention.inactivity-threshold-days must be > 0 (was " +
                    "$inactivityThresholdDays); at or below zero every account is overdue and the " +
                    "sweep deletes the whole user table.",
            )
        }

        if (warningLeadTimeDays < 0) {
            throw IllegalStateException(
                "tabmates.account-retention.warning-lead-time-days must be >= 0 (was $warningLeadTimeDays)",
            )
        }

        // warnCutoff = now - (threshold - leadTime). Once the lead time reaches the threshold that
        // lands on or after `now`, so the warning window stops meaning "dormant" and matches every
        // user who is not yet overdue — active accounts included.
        if (warningLeadTimeDays >= inactivityThresholdDays) {
            throw IllegalStateException(
                "tabmates.account-retention.warning-lead-time-days ($warningLeadTimeDays) must be " +
                    "less than inactivity-threshold-days ($inactivityThresholdDays); otherwise the " +
                    "warning window inverts and active users are mailed a deletion notice.",
            )
        }

        if (warningBatchSize <= 0 || deletionBatchSize <= 0) {
            throw IllegalStateException(
                "tabmates.account-retention batch sizes must be > 0 (warning=$warningBatchSize, " +
                    "deletion=$deletionBatchSize)",
            )
        }
    }
}
