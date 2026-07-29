package de.tabmates.server.user.api.config

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.domain.model.ClientVersion
import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.clientversion.ClientBuildTokenVerifier
import de.tabmates.server.user.infra.clientversion.ClientVersionPolicyStore
import de.tabmates.server.user.infra.config.ClientVersionConfig
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper

/**
 * Rejects clients whose declared version is below the supported floor, and flags clients that are
 * merely behind the latest one.
 *
 * This is a servlet filter placed **before `ApiKeyFilter`**, not a `HandlerInterceptor` like the
 * Turnstile check. Interceptors run after the security chain, so a client whose access token has
 * expired would be answered `401` before ever seeing `426` and could never reach its update dialog.
 * `/api/auth/refresh` is intentionally not exempt, which makes that ordering load-bearing —
 * `ClientVersionGateOrderingTest` in `app` is what keeps it from silently regressing.
 *
 * **`426` means, and only means, "updating fixes this".** Every other rejection here is a `403`:
 * a bad build token or a platform mismatch survives an update untouched, so answering those with
 * `426` would tell the whole user base to update, then leave them just as blocked afterwards.
 *
 * The version claim is self-reported and therefore spoofable by a rebuilt client; the build token
 * raises the bar but does not close it. The durable enforcement for a breaking API change is
 * removing the old endpoint — this gate exists to turn a confusing failure into a clear prompt.
 */
@Component
class ClientVersionFilter(
    private val config: ClientVersionConfig,
    private val policyStore: ClientVersionPolicyStore,
    private val tokenVerifier: ClientBuildTokenVerifier,
    private val allowedWebOrigins: AllowedWebOrigins,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(ClientVersionFilter::class.java)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val path = request.requestURI

        if (!isGuarded(path) || isPreflight(request) || isSkipped(path)) {
            filterChain.doFilter(request, response)
            return
        }

        // Evaluated and counted on every request, enforced only when the gate is on. That is what
        // makes rollout step 1 measurable: with `enabled=false` the counter already shows exactly
        // who would have been blocked, without a single user being affected.
        val decision = evaluate(request, path)
        record(decision)

        // Advertising a newer release blocks nobody, so it is emitted whether or not the gate is
        // enforcing. Withholding it while `enabled=false` would make rollout step 1 the one phase
        // during which an up-to-date-enough client is told nothing at all.
        if (decision is Decision.Allow) {
            decision.newerRelease?.let { response.setHeader(LATEST_VERSION_HEADER, it.toString()) }
        }

        if (!enforcing()) {
            filterChain.doFilter(request, response)
            return
        }

        when (decision) {
            is Decision.Allow -> filterChain.doFilter(request, response)
            is Decision.Deny -> reject(response, decision)
        }
    }

    /**
     * The gate is on only when config says so *and* the Redis kill switch has not been thrown.
     * Config alone would mean a redeploy is the only way out of a misfiring gate.
     */
    private fun enforcing() = config.enabled && policyStore.gateEnabled()

    private fun evaluate(
        request: HttpServletRequest,
        path: String,
    ): Decision {
        // Resolved up front because the two "no usable platform" denials below need it too: it is
        // the only platform signal available when the header itself is missing or unreadable.
        //
        // Binding the declared platform to the origin signal stops a client from *accidentally*
        // declaring the wrong platform; it does not stop a deliberate one, because `Origin` is just
        // a header and any non-browser caller can set it (see `AllowedWebOrigins`). Claiming `web`
        // therefore remains a way to skip the build token entirely — which is why the token is
        // described as raising the bar rather than as a boundary.
        val isWebRequest = allowedWebOrigins.matches(request)

        val rawVersion = readVersionHeader(request, path)
        if (rawVersion.isNullOrBlank()) {
            return unidentified(
                isWebRequest,
                "CLIENT_VERSION_MISSING",
                "This client did not identify its version.",
            )
        }

        val version = ClientVersion.parse(rawVersion)
        if (version == null) {
            log.debug("Unparseable client version header \"{}\" on {}", sanitised(rawVersion), path)
            return unidentified(
                isWebRequest,
                "CLIENT_VERSION_INVALID",
                "Unrecognised client version.",
            )
        }

        if ((version.platform == ClientPlatform.WEB) != isWebRequest) {
            return Decision.Deny(
                version.platform,
                HttpStatus.FORBIDDEN,
                "CLIENT_PLATFORM_MISMATCH",
                "Declared platform does not match the request origin.",
            )
        }

        // Web carries no build token by construction — a secret shipped in a browser bundle is
        // readable in DevTools, the same reason ApiKeyFilter exempts web origins from the API key.
        if (!isWebRequest && !tokenVerifier.verify(version, readTokenHeader(request, path))) {
            log.warn("Rejected {}: invalid build token", version)
            return Decision.Deny(
                version.platform,
                HttpStatus.FORBIDDEN,
                "CLIENT_TOKEN_INVALID",
                "This client build could not be verified.",
            )
        }

        val policy = policyStore.policyFor(version.platform)
        if (policy == null) {
            log.warn("Rejected {}: no update URL configured for this platform", version)
            return Decision.Deny(
                version.platform,
                HttpStatus.FORBIDDEN,
                "CLIENT_PLATFORM_UNSUPPORTED",
                "This client platform is not supported.",
            )
        }

        val latest = policyStore.latest()

        if (version.version < policy.minSupported) {
            log.info("Blocked {}: below minimum supported {}", version, policy.minSupported)
            return Decision.Deny(
                platform = version.platform,
                status = HttpStatus.UPGRADE_REQUIRED,
                code = "CLIENT_VERSION_UNSUPPORTED",
                message = "This app version is no longer supported.",
                minSupported = policy.minSupported,
                updateUrl = policy.updateUrl,
                latest = latest,
            )
        }

        // Purely informational — there is no "recommended" threshold. The server states the fact
        // that a newer release exists and the client decides whether to prompt.
        return Decision.Allow(version.platform, latest.takeIf { version.version < it })
    }

    /**
     * A `403` for a request whose platform could not be established at all — the header was absent
     * or unreadable, so there is nothing to look a policy up by.
     *
     * These two rejections are the ones every build shipped *before* the gate will hit, so an empty
     * body would leave the whole pre-gate install base with no numbers and nowhere to go. The status
     * stays `403` — `426` is reserved for "your version is below the floor", and a client that never
     * sent a version has not made that claim — but the response carries what can be established
     * without a platform:
     *
     * - `latestVersion` and `minSupportedVersion` are global values, so they are always included.
     * - `updateUrl` is per platform and only `web` is derivable here, from the request origin. A
     *   native caller gets none rather than a guess between Play Store, GitHub and the App Store,
     *   which is the download-and-still-blocked loop this endpoint exists to avoid.
     */
    private fun unidentified(
        isWebRequest: Boolean,
        code: String,
        message: String,
    ) = Decision.Deny(
        platform = null,
        status = HttpStatus.FORBIDDEN,
        code = code,
        message = message,
        minSupported = policyStore.minSupported(),
        updateUrl = if (isWebRequest) policyStore.policyFor(ClientPlatform.WEB)?.updateUrl else null,
        latest = policyStore.latest(),
    )

    /**
     * One counter, tagged by outcome and platform. Deliberately no version tag: that is caller-
     * controlled and unbounded, and a metrics backend does not forgive unbounded label cardinality.
     */
    private fun record(decision: Decision) {
        meterRegistry
            .counter(
                CHECK_METRIC,
                "outcome",
                decision.outcome,
                "platform",
                decision.platform?.wireName ?: "unknown",
                "enforcing",
                enforcing().toString(),
            ).increment()
    }

    private fun reject(
        response: HttpServletResponse,
        deny: Decision.Deny,
    ) {
        // Field names match `AppVersionDto` on purpose: a client should not have to bind the same
        // two facts under two different names depending on whether it asked or was told. There is
        // no `mandatory` flag — the status code already carries that, and the flag was always true.
        val body =
            buildMap<String, Any> {
                put("code", deny.code)
                put("message", deny.message)
                deny.latest?.let { put("latestVersion", it.toString()) }
                deny.minSupported?.let { put("minSupportedVersion", it.toString()) }
                // Carried on every `426`, and on a `403` only when the platform was never
                // established (see `unidentified`). The `403`s that *do* know their platform —
                // bad token, platform mismatch, unsupported platform — deliberately offer no
                // URL: following one would not fix any of them, and offering it invites a
                // download-and-still-blocked loop.
                deny.updateUrl?.let { put("updateUrl", it) }
            }

        response.status = deny.status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(objectMapper.writeValueAsString(body))
    }

    private fun isGuarded(path: String) = path.startsWith("/api/") || path.startsWith("/ws/")

    /**
     * CORS preflights never carry custom headers, so they cannot be version-checked. Gate on the
     * preflight header so only genuine preflights bypass, not every OPTIONS request — the same
     * guard `ApiKeyFilter` uses. The actual request that follows is still checked.
     */
    private fun isPreflight(request: HttpServletRequest) =
        request.method.equals("OPTIONS", ignoreCase = true) &&
            request.getHeader("Access-Control-Request-Method") != null

    /**
     * Exact match, or prefix followed by `/`. A bare `startsWith` would let `/api/app-versions`
     * or `/api/app-version-evil` skip the gate.
     */
    private fun isSkipped(path: String) = SKIP_PATHS.any { path == it || path.startsWith("$it/") }

    /**
     * Header values are caller-controlled, so anything echoed into a log line is too. Strip CR/LF
     * (which would otherwise forge whole log entries) and cap the length.
     */
    private fun sanitised(raw: String) = raw.replace(CONTROL_CHARS, "").take(MAX_LOGGED_LENGTH)

    private fun readVersionHeader(
        request: HttpServletRequest,
        path: String,
    ) = read(request, path, VERSION_HEADER, VERSION_PARAM)

    private fun readTokenHeader(
        request: HttpServletRequest,
        path: String,
    ) = read(request, path, TOKEN_HEADER, TOKEN_PARAM)

    /**
     * Browsers cannot set headers on a WebSocket handshake, so both values may arrive as query
     * parameters there; every other route requires the header. Mirrors `JwtAuthFilter`.
     */
    private fun read(
        request: HttpServletRequest,
        path: String,
        header: String,
        parameter: String,
    ): String? =
        request.getHeader(header)
            ?: request.takeIf { path in WS_HANDSHAKE_PATHS }?.getParameter(parameter)

    /** The verdict for one request, separated from acting on it so it can be counted either way. */
    private sealed interface Decision {
        val platform: ClientPlatform?
        val outcome: String

        data class Allow(
            override val platform: ClientPlatform?,
            /** Set only when a newer release exists, and only then is the header emitted. */
            val newerRelease: SemanticVersion?,
        ) : Decision {
            override val outcome get() = "pass"
        }

        data class Deny(
            override val platform: ClientPlatform?,
            val status: HttpStatus,
            val code: String,
            val message: String,
            /**
             * Held separately rather than as a `ClientVersionPolicy`, because the two travel apart:
             * a platform-unknown `403` can still state the global floor while having no per-platform
             * URL to offer.
             */
            val minSupported: SemanticVersion? = null,
            val updateUrl: String? = null,
            val latest: SemanticVersion? = null,
        ) : Decision {
            override val outcome get() = code.removePrefix("CLIENT_").lowercase()
        }
    }

    companion object {
        const val VERSION_HEADER = "X-Client-Version"
        const val TOKEN_HEADER = "X-Client-Token"
        const val LATEST_VERSION_HEADER = "X-Client-Latest-Version"

        const val CHECK_METRIC = "tabmates.client_version.check"

        private const val VERSION_PARAM = "client_version"
        private const val TOKEN_PARAM = "client_token"

        private const val MAX_LOGGED_LENGTH = 32
        private val CONTROL_CHARS = Regex("""[\p{Cntrl}]""")

        private val WS_HANDSHAKE_PATHS = setOf("/ws/group", "/api/notifications/stream")

        // Only paths that `isGuarded` would otherwise catch belong here — /actuator, /v3/api-docs
        // and /swagger-ui are already outside /api/ and /ws/, so listing them was dead weight that
        // implied a protection they never provided.
        private val SKIP_PATHS =
            setOf(
                // A blocked client must always be able to read the policy that tells it how to fix
                // itself, so this endpoint can never be version-gated.
                "/api/app-version",
            )
    }
}
