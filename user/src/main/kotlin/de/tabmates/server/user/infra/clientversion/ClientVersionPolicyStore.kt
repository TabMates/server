package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.config.ClientVersionConfig
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * The effective answer for one platform: the global floor plus that platform's download page. Only
 * `minSupported` can block, and it is never learned.
 */
data class ClientVersionPolicy(
    val minSupported: SemanticVersion,
    val updateUrl: String,
)

/**
 * Resolves the effective client-version policy and the advertised `latest`.
 *
 * Two independent things live here, and the separation is the point:
 *
 * - **`min-supported`** is one global value from config or a Redis override, and is the only value
 *   that can 426 anyone. **Nothing learned from the network may ever move it.** A wrong `latest`
 *   costs a premature update prompt; a wrong hard floor would block every user at once.
 * - **`latest`** is likewise a single global value — the clients are one multiplatform monorepo with
 *   one tag stream — learned from the release feed and used only to inform. It is floored by
 *   `min-supported`, never the other way round; see [latest].
 *
 * Alongside them sits [gateEnabled], the Redis kill switch — the one lever that can stop the gate
 * outright without a redeploy, for the failures that lowering the floor cannot touch.
 *
 * All three are polled on a schedule rather than per request: the gate sits in front of every call,
 * so a round trip there would tax the whole API.
 *
 * **This fails open to config, deliberately unlike `IpRateLimiter`, which fails closed.** A Redis
 * outage that takes out rate limiting degrades a handful of endpoints; a Redis outage that took out
 * this lookup would 426 every client of every platform at once. Do not "fix" the asymmetry.
 */
@Component
class ClientVersionPolicyStore(
    private val config: ClientVersionConfig,
    private val redisTemplate: StringRedisTemplate,
    private val releaseFeedClient: ReleaseFeedClient,
) {
    private val logger = LoggerFactory.getLogger(ClientVersionPolicyStore::class.java)

    // ClientVersionConfig.validate() already proved both of these parse. Resolved once rather than
    // per call: `minSupported()` and `latest()` sit on the request path of the entire API.
    private val configuredMinSupported: SemanticVersion by lazy {
        SemanticVersion.parse(config.minSupported) ?: SemanticVersion.ZERO
    }

    private val configuredLatest: SemanticVersion by lazy {
        SemanticVersion.parse(config.latest) ?: SemanticVersion.ZERO
    }

    @Volatile
    private var overrideMinSupported: SemanticVersion? = null

    @Volatile
    private var gateDisabledByOperator: Boolean = false

    @Volatile
    private var learnedLatest: SemanticVersion? = null

    /** Null only when the platform has no download page configured. */
    fun policyFor(platform: ClientPlatform): ClientVersionPolicy? {
        val updateUrl = config.updateUrlFor(platform) ?: return null
        return ClientVersionPolicy(minSupported(), updateUrl)
    }

    /** The hard floor: a Redis override if one is set, otherwise the configured baseline. */
    fun minSupported(): SemanticVersion = overrideMinSupported ?: configuredMinSupported

    /**
     * The runtime kill switch, and the *only* way to stop the gate without a redeploy.
     *
     * Lowering the floor cannot do this job: `min-supported` has no bearing on a missing header, an
     * unverifiable build token or a platform mismatch, which are the likeliest ways this misfires —
     * a botched build-secret rotation blocks everyone at a floor of `0.0.0` just as thoroughly.
     *
     * The parsing is deliberately lopsided. An absent key, or an affirmative one, leaves
     * `tabmates.client-version.enabled` in charge; **any other present value turns the gate off**,
     * typos included. This is the key an operator reaches for while the gate is wrongly blocking
     * production, so a fumbled value has to resolve towards "off", never back towards "on".
     */
    fun gateEnabled(): Boolean = !gateDisabledByOperator

    /**
     * The advertised latest version: whatever was learned, never below the configured seed and never
     * below the floor being enforced.
     *
     * The floor is part of that maximum because the feed lags it by design: a tag counts only once
     * it is older than `settle-duration` (4 h), so raising `min-supported` to a fresh release leaves
     * the feed still reporting the previous one. Without the clamp a `426` would name a `latest`
     * below the floor it just refused — telling a client to update to a build that fails too — and
     * `/api/app-version` would read as "up to date" to a client that cannot make a single call.
     *
     * This does **not** cross the safety invariant above. The invariant bans the network from moving
     * the floor; this runs the other way, letting the manual floor inform the advisory value. Both
     * inputs here are operator-set, so nothing learned can raise what blocks anyone.
     *
     * Clamping happens on read, not in [publishLearnedLatest]: the stored value is monotonic, so
     * folding a floor into it would strand `latest` up there after the floor came back down.
     */
    fun latest(): SemanticVersion = maxOf(configuredLatest, learnedLatest ?: SemanticVersion.ZERO, minSupported())

    /**
     * Three plain `GET`s rather than one `MGET`: they run every 15 s against a local Redis, so the
     * round trips are free, and keeping them separate means each override reads and stubs on its
     * own terms. A failure on any one leaves *all* three at their last known values — a partial
     * refresh is a worse state to reason about than a skipped one.
     */
    @Scheduled(fixedDelay = REDIS_REFRESH_INTERVAL_MS)
    fun refreshFromRedis() {
        val (rawFloor, rawSwitch, rawLatest) =
            try {
                // Inside the try, not hoisted: obtaining the operations handle can itself fail when
                // the connection factory is down, and that has to fail open like everything else.
                val ops = redisTemplate.opsForValue()
                Triple(ops.get(MIN_SUPPORTED_KEY), ops.get(ENABLED_KEY), ops.get(LATEST_KEY))
            } catch (e: Exception) {
                logger.warn(
                    "Redis unavailable while refreshing client-version overrides; keeping the last known values",
                    e,
                )
                return
            }

        applyMinSupported(rawFloor)
        applyGateSwitch(rawSwitch)
        applyLearnedLatest(rawLatest)
    }

    /**
     * A bare version string rather than JSON: this is typed by hand under pressure, so there is
     * deliberately nothing to get syntactically wrong. Anything unparseable is ignored rather than
     * applied, so a typo cannot brick every client at once. `DEL` reverts to config.
     */
    private fun applyMinSupported(raw: String?) {
        val parsed = if (raw.isNullOrBlank()) null else SemanticVersion.parse(raw)
        if (!raw.isNullOrBlank() && parsed == null) {
            logger.warn("Ignoring unparseable {} value \"{}\"", MIN_SUPPORTED_KEY, raw)
        }
        overrideMinSupported = parsed
    }

    /** See [gateEnabled] for why an unrecognised value disables rather than being ignored. */
    private fun applyGateSwitch(raw: String?) {
        val normalised = raw?.trim()?.lowercase()
        val disabled =
            when {
                normalised.isNullOrEmpty() -> false
                normalised in AFFIRMATIVE -> false
                else -> true
            }

        if (disabled && normalised !in NEGATIVE) {
            logger.warn(
                "Unrecognised {} value \"{}\"; treating it as a request to disable the gate",
                ENABLED_KEY,
                raw,
            )
        }
        if (disabled != gateDisabledByOperator) {
            logger.warn(
                "Client version gate {} by the {} override",
                if (disabled) "DISABLED" else "re-enabled",
                ENABLED_KEY,
            )
        }
        gateDisabledByOperator = disabled
    }

    /**
     * Polls the release feed for the newest settled tag.
     *
     * Runs on every instance — there is no distributed lock in this codebase, and none is needed:
     * the work is idempotent, the write is monotonic, and a few redundant requests per hour sit far
     * under GitHub's unauthenticated limit. Failures are logged and swallowed, leaving the last
     * known good value in place, the same shape as `CurrencyService.scheduledRefresh`.
     */
    @Scheduled(fixedDelayString = "\${tabmates.client-version.release-feed.poll-interval:30m}")
    fun refreshLatestFromFeed() {
        if (!config.releaseFeed.enabled) return

        runCatching { releaseFeedClient.fetchLatest(Instant.now()) }
            .onFailure { logger.warn("Release feed unavailable; keeping the last known latest version", it) }
            .getOrNull()
            ?.let { publishLearnedLatest(it) }
    }

    /**
     * Stores a newly learned version, but only ever upwards.
     *
     * Monotonicity doubles as the manual escape hatch: an operator can
     * `SET client_version:latest 0.0.30` to advertise a release immediately instead of waiting out
     * the settle delay, and the poller will not walk it back.
     *
     * The read-then-write is not atomic across instances. Two pollers racing can briefly leave the
     * lower of two values stored; the next poll corrects it, and the value is advisory anyway, so a
     * Lua CAS would buy nothing worth the machinery.
     */
    private fun publishLearnedLatest(fetched: SemanticVersion) {
        val current = learnedLatest
        if (current != null && fetched <= current) return

        learnedLatest = fetched
        try {
            val stored = SemanticVersion.parse(redisTemplate.opsForValue().get(LATEST_KEY))
            if (stored == null || fetched > stored) {
                redisTemplate.opsForValue().set(LATEST_KEY, fetched.toString())
                logger.info("Advertised client version is now {}", fetched)
            }
        } catch (e: Exception) {
            logger.warn("Could not persist the learned latest version to Redis; it stays in memory only", e)
        }
    }

    /**
     * Picks up both the poller's writes from other instances and any manual override.
     *
     * A manual `SET` may legitimately lower the value, so this trusts Redis rather than clamping.
     * Note the limit on that: [latest] never reports below `tabmates.client-version.latest` nor
     * below the enforced floor, so a rollback can only be advertised down as far as the higher of
     * the two. Keep the seed at `0.0.0` in production — which is its default — and the floor is what
     * bounds the hatch, which is the right bound anyway: advertising below the floor would name a
     * version that is itself refused.
     */
    private fun applyLearnedLatest(raw: String?) {
        val stored = SemanticVersion.parse(raw) ?: return
        if (stored != learnedLatest) {
            learnedLatest = stored
        }
    }

    companion object {
        private const val MIN_SUPPORTED_KEY = "client_version:min-supported"
        private const val ENABLED_KEY = "client_version:enabled"
        private const val LATEST_KEY = "client_version:latest"
        private const val REDIS_REFRESH_INTERVAL_MS = 15_000L

        private val AFFIRMATIVE = setOf("true", "1", "on", "yes", "enabled")
        private val NEGATIVE = setOf("false", "0", "off", "no", "disabled")
    }
}
