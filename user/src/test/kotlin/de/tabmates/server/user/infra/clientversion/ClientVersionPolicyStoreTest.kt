package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.config.ClientVersionConfig
import de.tabmates.server.user.infra.config.ClientVersionConfig.ReleaseFeed
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientVersionPolicyStoreTest {
    // The default floor sits below every version used in the `latest` cases on purpose: `latest()`
    // is floored by `min-supported`, so a high default would mask what those cases are asserting.
    // The floor cases below opt into 2.0.0 explicitly.
    private fun config(
        minSupported: String = "0.0.1",
        latest: String = "0.0.10",
        feedEnabled: Boolean = true,
        updateUrls: Map<String, String> = mapOf("android" to "https://play.example/app"),
    ) = ClientVersionConfig(
        enabled = true,
        buildSecrets = "a-secret",
        minSupported = minSupported,
        latest = latest,
        releaseFeed = ReleaseFeed(enabled = feedEnabled),
        updateUrls = updateUrls.toMutableMap(),
    )

    private class Fixture(
        val store: ClientVersionPolicyStore,
        val written: MutableList<String>,
    )

    private fun fixture(
        config: ClientVersionConfig = config(),
        redisValues: Map<String, String?> = emptyMap(),
        redisThrows: Boolean = false,
        feed: ReleaseFeedClient = ReleaseFeedClient { null },
    ): Fixture {
        val written = mutableListOf<String>()
        val ops = mockk<ValueOperations<String, String>>()
        val redis = mockk<StringRedisTemplate>()

        if (redisThrows) {
            every { redis.opsForValue() } throws IllegalStateException("redis down")
        } else {
            every { redis.opsForValue() } returns ops
            every { ops.get(any()) } answers { redisValues[firstArg()] }
            val value = slot<String>()
            every { ops.set(any(), capture(value)) } answers { written += value.captured }
        }

        return Fixture(ClientVersionPolicyStore(config, redis, feed), written)
    }

    private fun feedReturning(version: String?) = ReleaseFeedClient { SemanticVersion.parse(version) }

    private fun failingFeed() = ReleaseFeedClient { throw IllegalStateException("github down") }

    // --- the hard floor ------------------------------------------------------

    @Test
    fun `resolves min-supported from config when no override is set`() {
        val f = fixture(config = config(minSupported = "2.0.0"))
        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(2, 0, 0), f.store.minSupported())
        assertEquals(SemanticVersion(2, 0, 0), f.store.policyFor(ClientPlatform.ANDROID)!!.minSupported)
    }

    @Test
    fun `the floor is global, so every platform gets the same one`() {
        val urls = ClientPlatform.entries.associate { it.wireName to "https://x/${it.wireName}" }
        val f = fixture(config = config(minSupported = "2.0.0", updateUrls = urls))
        f.store.refreshFromRedis()

        ClientPlatform.entries.forEach {
            assertEquals(SemanticVersion(2, 0, 0), f.store.policyFor(it)!!.minSupported, "platform $it")
        }
    }

    @Test
    fun `a platform with no update url has no policy`() {
        val f = fixture()
        f.store.refreshFromRedis()

        assertNull(f.store.policyFor(ClientPlatform.DESKTOP))
    }

    @Test
    fun `a redis override wins over config`() {
        val f = fixture(redisValues = mapOf(MIN_SUPPORTED_KEY to "2.9.0"))
        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(2, 9, 0), f.store.minSupported())
        assertEquals("https://play.example/app", f.store.policyFor(ClientPlatform.ANDROID)!!.updateUrl)
    }

    @Test
    fun `an override may also lower the floor, which is how a bad raise is undone`() {
        val f = fixture(redisValues = mapOf(MIN_SUPPORTED_KEY to "1.0.0"))
        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(1, 0, 0), f.store.minSupported())
    }

    @Test
    fun `a malformed override is ignored rather than applied, so a typo cannot brick every client`() {
        listOf("not a version", "2.9", "v2.9.0", "").forEach { raw ->
            val f =
                fixture(
                    config = config(minSupported = "2.0.0"),
                    redisValues = mapOf(MIN_SUPPORTED_KEY to raw),
                )
            f.store.refreshFromRedis()

            assertEquals(
                SemanticVersion(2, 0, 0),
                f.store.minSupported(),
                "expected config baseline to survive override \"$raw\"",
            )
        }
    }

    @Test
    fun `clearing the key reverts to config`() {
        val overridden =
            fixture(
                config = config(minSupported = "2.0.0"),
                redisValues = mapOf(MIN_SUPPORTED_KEY to "2.9.0"),
            )
        overridden.store.refreshFromRedis()
        assertEquals(SemanticVersion(2, 9, 0), overridden.store.minSupported())

        // DEL, i.e. the key now reads back as null.
        val reverted = fixture(config = config(minSupported = "2.0.0"))
        reverted.store.refreshFromRedis()

        assertEquals(SemanticVersion(2, 0, 0), reverted.store.minSupported())
    }

    @Test
    fun `a redis outage falls back to config rather than blocking every client`() {
        val f = fixture(config = config(minSupported = "2.0.0"), redisThrows = true)

        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(2, 0, 0), f.store.minSupported())
    }

    // --- the kill switch -----------------------------------------------------

    @Test
    fun `the gate is on by default, leaving config in charge`() {
        val f = fixture()
        f.store.refreshFromRedis()

        assertTrue(f.store.gateEnabled())
    }

    @Test
    fun `a negative kill switch value turns the gate off`() {
        listOf("false", "0", "off", "no", "disabled", "FALSE", " false ").forEach { raw ->
            val f = fixture(redisValues = mapOf(ENABLED_KEY to raw))
            f.store.refreshFromRedis()

            assertFalse(f.store.gateEnabled(), "expected \"$raw\" to disable the gate")
        }
    }

    @Test
    fun `an affirmative value leaves the gate alone`() {
        listOf("true", "1", "on", "yes", "enabled").forEach { raw ->
            val f = fixture(redisValues = mapOf(ENABLED_KEY to raw))
            f.store.refreshFromRedis()

            assertTrue(f.store.gateEnabled(), "expected \"$raw\" to leave config in charge")
        }
    }

    /**
     * The opposite convention to the floor override, on purpose. A typo in the floor must not brick
     * clients, so it is ignored; a typo in the key an operator reaches for *while* the gate is
     * wrongly blocking production must not quietly re-enable it, so it disables.
     */
    @Test
    fun `an unrecognised value disables rather than reverting to config`() {
        // Blank is deliberately absent from this list: whitespace is indistinguishable from an
        // unset key and reads as "no override", the same as it does for the floor.
        listOf("flase", "nope", "0.0.0").forEach { raw ->
            val f = fixture(redisValues = mapOf(ENABLED_KEY to raw))
            f.store.refreshFromRedis()

            assertFalse(f.store.gateEnabled(), "expected \"$raw\" to be read as a request to disable")
        }
    }

    @Test
    fun `clearing the kill switch hands control back to config`() {
        val f = fixture(redisValues = mapOf(ENABLED_KEY to "false"))
        f.store.refreshFromRedis()
        assertFalse(f.store.gateEnabled())

        val reverted = fixture()
        reverted.store.refreshFromRedis()

        assertTrue(reverted.store.gateEnabled())
    }

    @Test
    fun `a redis outage leaves the gate as it was rather than flipping it`() {
        val f = fixture(redisThrows = true)

        f.store.refreshFromRedis()

        assertTrue(f.store.gateEnabled())
    }

    // --- learned latest ------------------------------------------------------

    @Test
    fun `latest falls back to the configured seed before anything is learned`() {
        assertEquals(SemanticVersion(0, 0, 10), fixture().store.latest())
    }

    @Test
    fun `a learned version above the seed wins and is persisted`() {
        val f = fixture(feed = feedReturning("0.0.22"))

        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(0, 0, 22), f.store.latest())
        assertEquals(listOf("0.0.22"), f.written)
    }

    @Test
    fun `the configured seed acts as a floor for a lower learned version`() {
        val f = fixture(config = config(latest = "0.0.30"), feed = feedReturning("0.0.22"))

        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(0, 0, 30), f.store.latest())
    }

    @Test
    fun `learning is monotonic, so a manual override is never walked back`() {
        val f = fixture(feed = feedReturning("0.0.22"))
        f.store.refreshLatestFromFeed()
        f.written.clear()

        // Feed regresses, e.g. a release was deleted.
        val regressed = fixture(feed = feedReturning("0.0.15")).store
        regressed.refreshLatestFromFeed()
        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(0, 0, 22), f.store.latest())
        assertEquals(emptyList(), f.written)
    }

    @Test
    fun `a manual redis value is picked up, including one below what was learned`() {
        val f = fixture(redisValues = mapOf(LATEST_KEY to "0.0.40"))

        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(0, 0, 40), f.store.latest())
    }

    @Test
    fun `a feed failure leaves the last known good in place`() {
        val f = fixture(feed = feedReturning("0.0.22"))
        f.store.refreshLatestFromFeed()

        val failing = fixture(feed = failingFeed())
        failing.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(0, 0, 22), f.store.latest())
        // The failing instance keeps its own seed rather than blowing up.
        assertEquals(SemanticVersion(0, 0, 10), failing.store.latest())
    }

    @Test
    fun `the feed is not polled while it is disabled`() {
        val f =
            fixture(
                config = config(feedEnabled = false),
                feed = { error("must not be called") },
            )

        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(0, 0, 10), f.store.latest())
    }

    /**
     * The safety invariant: nothing learned from the network may move the hard floor. A learned
     * latest far above min-supported must leave min-supported exactly where config put it.
     */
    @Test
    fun `a learned latest never moves min-supported`() {
        val f = fixture(config = config(minSupported = "2.0.0"), feed = feedReturning("9.9.9"))

        f.store.refreshFromRedis()
        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(9, 9, 9), f.store.latest())
        assertEquals(SemanticVersion(2, 0, 0), f.store.minSupported())
    }

    // --- latest is floored by min-supported ----------------------------------

    /**
     * The settle window routinely outpaces the floor: a tag counts only once it has settled, so raising
     * `min-supported` to a fresh release leaves the feed still reporting the previous one. Reporting
     * that lower value would name an update target that is itself refused.
     */
    @Test
    fun `latest never reports below the configured floor`() {
        val f =
            fixture(
                config = config(minSupported = "1.2.0", latest = "0.0.0"),
                feed = feedReturning("1.1.0"),
            )

        f.store.refreshLatestFromFeed()

        assertEquals(SemanticVersion(1, 2, 0), f.store.latest())
        assertEquals(SemanticVersion(1, 2, 0), f.store.minSupported())
        // Only what the feed said is persisted; the floor is applied on read.
        assertEquals(listOf("1.1.0"), f.written)
    }

    @Test
    fun `a redis floor override lifts latest too, and clearing it drops back`() {
        val redisValues = mutableMapOf<String, String?>(MIN_SUPPORTED_KEY to "1.5.0")
        val f = fixture(redisValues = redisValues, feed = feedReturning("1.1.0"))

        f.store.refreshLatestFromFeed()
        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(1, 5, 0), f.store.latest())
        assertEquals(listOf("1.1.0"), f.written)

        // DEL: because the clamp was never folded into the stored value, lowering the floor
        // immediately gives the feed's own answer back.
        redisValues.remove(MIN_SUPPORTED_KEY)
        f.store.refreshFromRedis()

        assertEquals(SemanticVersion(1, 1, 0), f.store.latest())
    }

    private companion object {
        const val MIN_SUPPORTED_KEY = "client_version:min-supported"
        const val ENABLED_KEY = "client_version:enabled"
        const val LATEST_KEY = "client_version:latest"
    }
}
