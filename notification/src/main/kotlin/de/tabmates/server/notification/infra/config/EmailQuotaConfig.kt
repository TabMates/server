package de.tabmates.server.notification.infra.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "tabmates.email.quota")
data class EmailQuotaConfig(
    /** Hard daily limit advertised by the email provider. */
    var limit: Int = 500,
    /** Stop sending once this many emails have been sent in the rolling window. */
    var threshold: Int = 450,
    /** Length of the rolling window in hours. */
    var windowHours: Long = 24,
    /**
     * Optional e-mail address that receives quota-milestone alerts.
     * Leave empty (default) to disable alerts.
     * Populated from the TABMATES_QUOTA_ALERT_EMAIL environment variable.
     */
    var alertEmail: String = "",
    /**
     * Sent-count milestones at which an alert e-mail is dispatched.
     * Each value is compared against the rolling-window count after each successful send.
     */
    var alertMilestones: List<Int> = listOf(100, 250, 400),
)
