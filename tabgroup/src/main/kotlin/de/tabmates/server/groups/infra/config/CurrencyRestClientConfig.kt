package de.tabmates.server.groups.infra.config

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

@Configuration
class CurrencyRestClientConfig {
    @Bean
    @Qualifier(CURRENCY_API_REST_CLIENT)
    fun currencyApiRestClient(config: CurrencyApiConfig): RestClient {
        val jsonMapper =
            JsonMapper
                .builder()
                .addModule(kotlinModule())
                .findAndAddModules(CurrencyRestClientConfig::class.java.classLoader)
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build()

        val requestFactory =
            JdkClientHttpRequestFactory().apply {
                setReadTimeout(Duration.ofSeconds(READ_TIMEOUT_SECONDS))
            }

        return RestClient
            .builder()
            .baseUrl(config.baseUrl)
            .defaultHeader("apikey", config.apiKey)
            .requestFactory(requestFactory)
            .configureMessageConverters { configurer ->
                configurer.withJsonConverter(JacksonJsonHttpMessageConverter(jsonMapper))
            }.build()
    }

    companion object {
        const val CURRENCY_API_REST_CLIENT = "currencyApiRestClient"
        private const val READ_TIMEOUT_SECONDS = 10L
    }
}
