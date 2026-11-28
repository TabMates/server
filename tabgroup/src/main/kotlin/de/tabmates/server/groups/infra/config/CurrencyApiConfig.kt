package de.tabmates.server.groups.infra.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "tabmates.currency-api")
data class CurrencyApiConfig(
    var apiKey: String = "",
    var baseUrl: String = "https://api.currencyapi.com",
)
