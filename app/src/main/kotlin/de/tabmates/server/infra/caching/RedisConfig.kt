package de.tabmates.server.infra.caching

import org.springframework.cache.annotation.EnableCaching
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.cache.RedisCacheConfiguration
import org.springframework.data.redis.cache.RedisCacheManager
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializationContext
import tools.jackson.databind.DefaultTyping
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import tools.jackson.module.kotlin.kotlinModule
import java.time.Duration

@Configuration
@EnableCaching
class RedisConfig {
    @Bean
    fun cacheManager(connectionFactory: LettuceConnectionFactory): RedisCacheManager {
        val polymorphicTypeValidator =
            BasicPolymorphicTypeValidator
                .builder()
                .allowIfSubType("java.util.")
                .allowIfSubType("java.math.")
                .allowIfSubType("java.time.")
                .allowIfSubType("kotlin.collections.")
                .allowIfSubType("de.tabmates.server.")
                .build()

        val objectMapper =
            JsonMapper
                .builder()
                .addModule(kotlinModule())
                .polymorphicTypeValidator(polymorphicTypeValidator)
                .activateDefaultTyping(polymorphicTypeValidator, DefaultTyping.NON_FINAL)
                .build()

        val cacheConfig =
            RedisCacheConfiguration
                .defaultCacheConfig()
                .entryTtl(Duration.ofHours(1L))
                .serializeValuesWith(
                    RedisSerializationContext.SerializationPair.fromSerializer(
                        GenericJacksonJsonRedisSerializer(objectMapper),
                    ),
                )

        return RedisCacheManager
            .builder(connectionFactory)
            .cacheDefaults(cacheConfig)
            .withCacheConfiguration(
                "tabEntries",
                cacheConfig.entryTtl(Duration.ofMinutes(30)),
            ).withCacheConfiguration(
                "currencies",
                cacheConfig.entryTtl(Duration.ofDays(7)),
            ).withCacheConfiguration(
                "currencyRates",
                cacheConfig.entryTtl(Duration.ofDays(7)),
            ).transactionAware()
            .build()
    }
}
