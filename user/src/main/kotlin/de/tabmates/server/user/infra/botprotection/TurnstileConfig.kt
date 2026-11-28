package de.tabmates.server.user.infra.botprotection

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "tabmates.turnstile")
data class TurnstileConfig(
    var enabled: Boolean = false,
    var secret: String = "",
    var verifyUrl: String = "https://challenges.cloudflare.com/turnstile/v0/siteverify",
) {
    /**
     * Fail fast rather than silently run the browser anti-abuse stack with no verifier: enabling
     * Turnstile without a secret would let every token "verify" against Cloudflare with a blank
     * secret and defeat the check. Startup aborts so the misconfiguration is caught at deploy time.
     */
    @PostConstruct
    fun validate() {
        if (enabled && secret.isBlank()) {
            throw IllegalStateException(
                "tabmates.turnstile.enabled is true but tabmates.turnstile.secret is blank — " +
                    "set TABMATES_TURNSTILE_SECRET or disable Turnstile explicitly.",
            )
        }
    }
}
