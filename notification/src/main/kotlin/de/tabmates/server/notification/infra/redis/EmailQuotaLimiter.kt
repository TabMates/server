package de.tabmates.server.notification.infra.redis

import de.tabmates.server.notification.infra.config.EmailQuotaConfig
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.Resource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * Tracks global email sends in a Redis sorted set using a sliding-window algorithm.
 *
 * Calls [checkAndRecord] before each send. If the rolling [EmailQuotaConfig.threshold]
 * has been reached within the configured window [QuotaResult.allowed] will be `false`
 * and the caller must skip the send.
 */
@Component
class EmailQuotaLimiter(
    private val redisTemplate: StringRedisTemplate,
    private val config: EmailQuotaConfig,
) {
    @Value("classpath:email_quota.lua")
    lateinit var quotaScriptResource: Resource

    private val quotaScript by lazy {
        val script = quotaScriptResource.inputStream.use { it.readBytes().decodeToString() }
        @Suppress("UNCHECKED_CAST")
        DefaultRedisScript(script, List::class.java as Class<List<Long>>)
    }

    /**
     * Atomically checks whether the quota threshold allows another send and, if so,
     * records it in the sliding window.
     *
     * @return [QuotaResult] with [QuotaResult.allowed] `true` when the send may proceed,
     *         `false` when the threshold is already reached.
     *         [QuotaResult.count] reflects the window count *after* this call
     *         (only meaningful when allowed is `true`).
     */
    fun checkAndRecord(): QuotaResult {
        val nowMs = System.currentTimeMillis()
        val windowMs = config.windowHours.hours.inWholeMilliseconds

        val result =
            redisTemplate.execute(
                quotaScript,
                listOf(QUOTA_KEY),
                nowMs.toString(),
                windowMs.toString(),
                config.threshold.toString(),
                UUID.randomUUID().toString(),
            )

        val count = result[0]
        val allowed = result[1] == 1L
        return QuotaResult(allowed = allowed, count = count)
    }

    data class QuotaResult(val allowed: Boolean, val count: Long)

    companion object {
        private const val QUOTA_KEY = "email_quota:global"
    }
}
