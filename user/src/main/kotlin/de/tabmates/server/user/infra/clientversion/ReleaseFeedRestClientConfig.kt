package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.infra.config.ClientVersionConfig
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.web.client.RestClient
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.Duration

/**
 * `RestClient` for the release feed, built the same way as `CurrencyRestClientConfig`: own request
 * factory with an explicit read timeout, and `SNAKE_CASE` so GitHub's `tag_name` / `published_at`
 * bind without per-field annotations.
 */
@Configuration
class ReleaseFeedRestClientConfig {
    @Bean
    @Qualifier(RELEASE_FEED_REST_CLIENT)
    fun releaseFeedRestClient(config: ClientVersionConfig): RestClient {
        val jsonMapper =
            JsonMapper
                .builder()
                .addModule(kotlinModule())
                .findAndAddModules(ReleaseFeedRestClientConfig::class.java.classLoader)
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build()

        val requestFactory =
            JdkClientHttpRequestFactory().apply {
                setReadTimeout(Duration.ofSeconds(READ_TIMEOUT_SECONDS))
            }

        return RestClient
            .builder()
            .defaultHeader("Accept", "application/vnd.github+json")
            .apply { builder ->
                // The repo is public, so a token is optional — it only buys rate-limit headroom
                // (60 requests/hour unauthenticated, per IP).
                if (config.releaseFeed.token.isNotBlank()) {
                    builder.defaultHeader("Authorization", "Bearer ${config.releaseFeed.token}")
                }
            }.requestFactory(requestFactory)
            .configureMessageConverters { configurer ->
                configurer.withJsonConverter(JacksonJsonHttpMessageConverter(jsonMapper))
            }.build()
    }

    companion object {
        const val RELEASE_FEED_REST_CLIENT = "releaseFeedRestClient"
        private const val READ_TIMEOUT_SECONDS = 10L
    }
}
