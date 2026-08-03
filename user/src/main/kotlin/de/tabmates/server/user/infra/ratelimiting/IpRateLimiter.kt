package de.tabmates.server.user.infra.ratelimiting

import de.tabmates.server.user.domain.exception.RateLimitException
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.Resource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class IpRateLimiter(
    private val redisTemplate: StringRedisTemplate,
) {
    @Value("classpath:ip_rate_limit.lua")
    lateinit var rateLimitResource: Resource

    private val rateLimitScript by lazy {
        var script =
            rateLimitResource.inputStream.use {
                it.readBytes().decodeToString()
            }
        @Suppress("UNCHECKED_CAST")
        (DefaultRedisScript(script, List::class.java as Class<List<Long>>))
    }

    /**
     * [bucket] identifies the counter, not the caller. It is usually `<ip>:<endpoint>`, but
     * `PasswordResetService` scopes by user instead — the limiter does not care, and naming this
     * `ipAddress` is what let the interceptor collapse every endpoint onto one counter.
     */
    fun <T> withRateLimit(
        bucket: String,
        maxRequestsPerIp: Int,
        resetsIn: Duration,
        action: () -> T,
    ): T {
        val key = "$IP_RATE_LIMIT_PREFIX:$bucket"
        val result =
            redisTemplate.execute(
                rateLimitScript,
                listOf(key),
                maxRequestsPerIp.toString(),
                resetsIn.seconds.toString(),
            )

        val attemptCount = result[0]

        return if (attemptCount <= maxRequestsPerIp) {
            action()
        } else {
            val ttl = result[1]
            throw RateLimitException(resetsInSeconds = ttl)
        }
    }

    companion object {
        private const val IP_RATE_LIMIT_PREFIX = "rate_limit:ip"
    }
}
