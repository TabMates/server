package de.tabmates.server.user.infra.botprotection

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration
@ConfigurationProperties(prefix = "tabmates.turnstile")
data class TurnstileConfig(
    var enabled: Boolean = false,
    var secret: String = "",
    var verifyUrl: String = "https://challenges.cloudflare.com/turnstile/v0/siteverify",
)
