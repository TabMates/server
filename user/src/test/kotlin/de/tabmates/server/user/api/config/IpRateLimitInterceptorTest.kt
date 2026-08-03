package de.tabmates.server.user.api.config

import de.tabmates.server.user.domain.exception.RateLimitException
import de.tabmates.server.user.infra.ratelimiting.IpRateLimiter
import de.tabmates.server.user.infra.ratelimiting.IpResolver
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.method.HandlerMethod
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpRateLimitInterceptorTest {
    private val ipRateLimiter = mockk<IpRateLimiter>()
    private val ipResolver = mockk<IpResolver>()

    private fun interceptor(applyLimit: Boolean = true) =
        IpRateLimitInterceptor(
            ipRateLimiter = ipRateLimiter,
            ipResolver = ipResolver,
            applyLimit = applyLimit,
        )

    /** Stand-in for a controller; the annotations mirror the real auth routes' differing budgets. */
    @Suppress("unused")
    class FakeController {
        @IpRateLimit(requests = 5, duration = 1L, unit = TimeUnit.DAYS)
        fun registerAnonymous() = Unit

        @IpRateLimit(requests = 10, duration = 1L, unit = TimeUnit.HOURS)
        fun refreshToken() = Unit

        fun unlimited() = Unit
    }

    private fun handler(methodName: String) =
        HandlerMethod(FakeController(), FakeController::class.java.getMethod(methodName))

    private fun runPreHandle(
        methodName: String,
        ip: String = "203.0.113.7",
        applyLimit: Boolean = true,
    ): Boolean {
        every { ipResolver.getClientIp(any()) } returns ip
        return interceptor(applyLimit).preHandle(
            MockHttpServletRequest(),
            MockHttpServletResponse(),
            handler(methodName),
        )
    }

    private fun captureBucket(
        methodName: String,
        ip: String = "203.0.113.7",
    ): String {
        val bucket = slot<String>()
        every {
            ipRateLimiter.withRateLimit(capture(bucket), any(), any(), any<() -> Boolean>())
        } returns true

        assertTrue(runPreHandle(methodName, ip))
        return bucket.captured
    }

    @Test
    fun `two endpoints on the same IP get separate buckets`() {
        val registerBucket = captureBucket("registerAnonymous")
        val refreshBucket = captureBucket("refreshToken")

        // The bug this guards: one shared ip-only key meant register-anonymous's 1-day window
        // pinned the TTL for refresh's 10/hour budget, locking the IP out for the rest of the day.
        assertFalse(registerBucket == refreshBucket)
    }

    @Test
    fun `the same endpoint on the same IP shares one bucket`() {
        assertEquals(captureBucket("refreshToken"), captureBucket("refreshToken"))
    }

    @Test
    fun `the same endpoint on different IPs gets separate buckets`() {
        assertFalse(
            captureBucket("refreshToken", ip = "203.0.113.7") ==
                captureBucket("refreshToken", ip = "198.51.100.4"),
        )
    }

    @Test
    fun `the bucket names both the caller and the handler`() {
        val bucket = captureBucket("refreshToken", ip = "203.0.113.7")

        assertTrue(bucket.startsWith("203.0.113.7:"), bucket)
        assertTrue(bucket.contains("FakeController"), bucket)
        assertTrue(bucket.contains("refreshToken"), bucket)
    }

    @Test
    fun `each endpoint's own limit and window reach the limiter`() {
        val maxRequests = slot<Int>()
        val resetsIn = slot<Duration>()
        every {
            ipRateLimiter.withRateLimit(any(), capture(maxRequests), capture(resetsIn), any<() -> Boolean>())
        } returns true

        runPreHandle("registerAnonymous")
        assertEquals(5, maxRequests.captured)
        assertEquals(Duration.ofDays(1), resetsIn.captured)

        runPreHandle("refreshToken")
        assertEquals(10, maxRequests.captured)
        assertEquals(Duration.ofHours(1), resetsIn.captured)
    }

    @Test
    fun `a rate-limited request is answered 429 and not forwarded`() {
        every { ipResolver.getClientIp(any()) } returns "203.0.113.7"
        every {
            ipRateLimiter.withRateLimit(any(), any(), any(), any<() -> Boolean>())
        } throws RateLimitException(resetsInSeconds = 60)

        val response = MockHttpServletResponse()
        val proceeded =
            interceptor().preHandle(MockHttpServletRequest(), response, handler("refreshToken"))

        assertFalse(proceeded)
        assertEquals(429, response.status)
    }

    @Test
    fun `an unannotated handler is never rate limited`() {
        assertTrue(runPreHandle("unlimited"))

        verify(exactly = 0) { ipRateLimiter.withRateLimit(any(), any(), any(), any<() -> Boolean>()) }
    }

    @Test
    fun `the limiter is bypassed entirely when apply-limit is off`() {
        assertTrue(runPreHandle("refreshToken", applyLimit = false))

        verify(exactly = 0) { ipRateLimiter.withRateLimit(any(), any(), any(), any<() -> Boolean>()) }
    }
}
