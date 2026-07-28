package de.tabmates.server.user.api.config

import de.tabmates.server.user.infra.clientversion.ClientBuildTokenVerifier
import de.tabmates.server.user.infra.clientversion.ClientVersionPolicyStore
import de.tabmates.server.user.infra.config.ClientVersionConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.json.JsonMapper
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gate runs ahead of the API key and JWT filters, so every rejection here lands regardless of
 * the caller's auth state — that is what keeps a blocked client's update dialog reachable. Which
 * *status* it lands with is the other half: `426` only where updating is the cure, `403` otherwise.
 */
class ClientVersionFilterTest {
    private val enabledKey = "client_version:enabled"
    private val webOrigin = "https://app.tabmates.de"
    private val secret = "test-secret"
    private val mapper = JsonMapper.builder().build()
    private val registry = SimpleMeterRegistry()

    private val config =
        ClientVersionConfig(
            enabled = true,
            buildSecrets = secret,
            minSupported = "2.0.0",
            latest = "3.0.0",
            updateUrls =
                mutableMapOf(
                    // desktop and ios are deliberately absent, to cover the unconfigured-platform
                    // case. Production config carries an entry for every platform; startup enforces
                    // that while the gate is enabled.
                    "android" to "https://play.example/app",
                    "web" to webOrigin,
                ),
        )

    /**
     * A store over a Redis that answers from [redisValues] and `null` for everything else, i.e. by
     * default every value resolves from config. Call `refreshFromRedis()` to make overrides land.
     */
    private fun store(
        cfg: ClientVersionConfig = config,
        redisValues: Map<String, String> = emptyMap(),
    ): ClientVersionPolicyStore {
        val ops = mockk<ValueOperations<String, String>>()
        every { ops.get(any()) } answers { redisValues[firstArg()] }

        val redis = mockk<StringRedisTemplate>()
        every { redis.opsForValue() } returns ops

        return ClientVersionPolicyStore(cfg, redis, { null })
    }

    private fun filter(
        cfg: ClientVersionConfig = config,
        policyStore: ClientVersionPolicyStore = store(cfg),
    ) = ClientVersionFilter(
        config = cfg,
        policyStore = policyStore,
        tokenVerifier = ClientBuildTokenVerifier(cfg),
        allowedWebOrigins = AllowedWebOrigins(rawOrigins = webOrigin),
        objectMapper = mapper,
        meterRegistry = registry,
    )

    private fun counted(
        outcome: String,
        platform: String,
    ) = registry
        .find(ClientVersionFilter.CHECK_METRIC)
        .tags("outcome", outcome, "platform", platform)
        .counter()
        ?.count()
        ?.toInt() ?: 0

    private fun token(canonical: String): String {
        val mac =
            Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            mac.doFinal(canonical.toByteArray(Charsets.UTF_8)),
        )
    }

    private fun nativeRequest(
        version: String,
        path: String = "/api/groups",
        withToken: Boolean = true,
    ) = MockHttpServletRequest("GET", path).apply {
        addHeader(ClientVersionFilter.VERSION_HEADER, version)
        if (withToken) {
            addHeader(ClientVersionFilter.TOKEN_HEADER, token(version.replace('/', '|')))
        }
    }

    private fun webRequest(
        version: String,
        path: String = "/api/groups",
    ) = MockHttpServletRequest("GET", path).apply {
        addHeader(HttpHeaders.ORIGIN, webOrigin)
        addHeader(ClientVersionFilter.VERSION_HEADER, version)
    }

    private fun run(
        request: MockHttpServletRequest,
        cfg: ClientVersionConfig = config,
        policyStore: ClientVersionPolicyStore = store(cfg),
    ): Pair<MockHttpServletResponse, MockFilterChain> {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter(cfg, policyStore).doFilter(request, response, chain)
        return response to chain
    }

    private val MockFilterChain.proceeded: Boolean
        get() = request != null

    private fun MockHttpServletResponse.code(): String? =
        mapper.readTree(contentAsString).get("code")?.stringValue()

    // --- happy paths -------------------------------------------------------

    @Test
    fun `a current native client passes`() {
        val (_, chain) = run(nativeRequest("android/3.0.0"))

        assertTrue(chain.proceeded)
    }

    @Test
    fun `a client exactly at the supported floor passes`() {
        val (_, chain) = run(nativeRequest("android/2.0.0"))

        assertTrue(chain.proceeded)
    }

    @Test
    fun `a web client passes with no build token`() {
        val (_, chain) = run(webRequest("web/3.0.0"))

        assertTrue(chain.proceeded)
    }

    // --- tiers -------------------------------------------------------------

    /**
     * The one case where `426` is the truthful answer, and the only one that carries an update URL.
     * Field names match `AppVersionDto` so the client binds one shape whether it asked or was told.
     */
    @Test
    fun `a client below the supported floor is blocked with the update payload`() {
        val (response, chain) = run(nativeRequest("android/1.9.9"))

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UPGRADE_REQUIRED.value(), response.status)

        val body = mapper.readTree(response.contentAsString)
        assertEquals("CLIENT_VERSION_UNSUPPORTED", body.get("code").stringValue())
        assertEquals("2.0.0", body.get("minSupportedVersion").stringValue())
        assertEquals("3.0.0", body.get("latestVersion").stringValue())
        assertEquals("https://play.example/app", body.get("updateUrl").stringValue())
    }

    @Test
    fun `a client behind latest passes and is told what latest is`() {
        val (response, chain) = run(nativeRequest("android/2.4.0"))

        assertTrue(chain.proceeded)
        assertEquals("3.0.0", response.getHeader(ClientVersionFilter.LATEST_VERSION_HEADER))
    }

    @Test
    fun `a client already on latest is told nothing`() {
        val (response, _) = run(nativeRequest("android/3.0.0"))

        assertNull(response.getHeader(ClientVersionFilter.LATEST_VERSION_HEADER))
    }

    @Test
    fun `web is told about latest too`() {
        val (response, chain) = run(webRequest("web/2.4.0"))

        assertTrue(chain.proceeded)
        assertEquals("3.0.0", response.getHeader(ClientVersionFilter.LATEST_VERSION_HEADER))
    }

    // --- missing / malformed ------------------------------------------------

    @Test
    fun `a request with no version header is blocked`() {
        val (response, chain) = run(MockHttpServletRequest("GET", "/api/groups"))

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.FORBIDDEN.value(), response.status)
        assertEquals("CLIENT_VERSION_MISSING", response.code())
    }

    @Test
    fun `an unparseable version is blocked`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(ClientVersionFilter.VERSION_HEADER, "android/banana")
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_INVALID", response.code())
    }

    /**
     * Every build shipped before the gate existed sends no header, so this is the rejection the
     * pre-gate install base lands on. It stays `403` — nothing claimed a version, so nothing is
     * below the floor — but an empty body would leave those users with no numbers at all. The two
     * global values are stateable without knowing the platform, so they are always stated.
     */
    @Test
    fun `a platform-unknown 403 still states the global versions`() {
        listOf(
            MockHttpServletRequest("GET", "/api/groups"),
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(ClientVersionFilter.VERSION_HEADER, "android/banana")
            },
        ).forEach { request ->
            val (response, _) = run(request)
            val body = mapper.readTree(response.contentAsString)

            assertEquals("2.0.0", body.get("minSupportedVersion").stringValue())
            assertEquals("3.0.0", body.get("latestVersion").stringValue())
        }
    }

    /**
     * `updateUrl` is per platform, and a request that never declared one leaves only the origin to
     * go on. A browser is identifiable, so it gets the web app; a native caller could be Play Store,
     * GitHub or the App Store, and a guess between them is worse than saying nothing.
     */
    @Test
    fun `a platform-unknown 403 offers an update url only to a browser`() {
        val (native, _) = run(MockHttpServletRequest("GET", "/api/groups"))
        assertNull(mapper.readTree(native.contentAsString).get("updateUrl"))

        val browser =
            MockHttpServletRequest("GET", "/api/groups").apply { addHeader(HttpHeaders.ORIGIN, webOrigin) }
        val (web, _) = run(browser)
        assertEquals(webOrigin, mapper.readTree(web.contentAsString).get("updateUrl").stringValue())
    }

    // --- platform / origin binding -----------------------------------------

    @Test
    fun `a native client cannot declare web to skip the build token`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(ClientVersionFilter.VERSION_HEADER, "web/2.8.1")
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_PLATFORM_MISMATCH", response.code())
    }

    @Test
    fun `a browser request cannot declare a native platform`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(HttpHeaders.ORIGIN, webOrigin)
                addHeader(ClientVersionFilter.VERSION_HEADER, "android/2.8.1")
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_PLATFORM_MISMATCH", response.code())
    }

    @Test
    fun `an unknown origin declaring web is blocked`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(HttpHeaders.ORIGIN, "https://evil.example")
                addHeader(ClientVersionFilter.VERSION_HEADER, "web/2.8.1")
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_PLATFORM_MISMATCH", response.code())
    }

    // --- build token --------------------------------------------------------

    @Test
    fun `a native client with no build token is blocked`() {
        val (response, chain) = run(nativeRequest("android/2.8.1", withToken = false))

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_TOKEN_INVALID", response.code())
    }

    @Test
    fun `a build token minted for another version is rejected`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addHeader(ClientVersionFilter.VERSION_HEADER, "android/2.8.1")
                addHeader(ClientVersionFilter.TOKEN_HEADER, token("android|2.0.0"))
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_TOKEN_INVALID", response.code())
    }

    // --- unconfigured platform ----------------------------------------------

    @Test
    fun `a platform with no configured policy is blocked`() {
        val (response, chain) = run(nativeRequest("desktop/2.8.1"))

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_PLATFORM_UNSUPPORTED", response.code())
    }

    /**
     * iOS reaches the policy lookup like any other native platform rather than dying at the parse
     * step. No iOS build ships yet, so it is unconfigured here and blocked for that reason — but
     * with `CLIENT_PLATFORM_UNSUPPORTED`, which config can fix, not `CLIENT_VERSION_INVALID`, which
     * it cannot.
     */
    @Test
    fun `an ios client is a recognised platform, not an unparseable version`() {
        val (response, chain) = run(nativeRequest("ios/2.8.1"))

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_PLATFORM_UNSUPPORTED", response.code())
    }

    @Test
    fun `every platform shares the one global floor`() {
        val cfg =
            config.copy(
                updateUrls =
                    mutableMapOf(
                        "android" to "https://play.example/app",
                        "desktop" to "https://github.example/releases",
                    ),
            )

        val (androidResponse, _) = run(nativeRequest("android/1.9.9"), cfg = cfg)
        val (desktopResponse, _) = run(nativeRequest("desktop/1.9.9"), cfg = cfg)

        listOf(androidResponse, desktopResponse).forEach {
            assertEquals(HttpStatus.UPGRADE_REQUIRED.value(), it.status)
            assertEquals("2.0.0", mapper.readTree(it.contentAsString).get("minSupportedVersion").stringValue())
        }
    }

    // --- status codes -------------------------------------------------------

    /**
     * The whole point of the split. Answering these `426` would tell the user base to update, and
     * leave every one of them just as blocked afterwards — with no way back other than a redeploy.
     */
    @Test
    fun `failures an update cannot fix are 403, not 426`() {
        val cases =
            mapOf(
                "CLIENT_VERSION_MISSING" to MockHttpServletRequest("GET", "/api/groups"),
                "CLIENT_VERSION_INVALID" to
                    MockHttpServletRequest("GET", "/api/groups").apply {
                        addHeader(ClientVersionFilter.VERSION_HEADER, "android/banana")
                    },
                "CLIENT_TOKEN_INVALID" to nativeRequest("android/2.8.1", withToken = false),
                "CLIENT_PLATFORM_MISMATCH" to
                    MockHttpServletRequest("GET", "/api/groups").apply {
                        addHeader(ClientVersionFilter.VERSION_HEADER, "web/2.8.1")
                    },
                "CLIENT_PLATFORM_UNSUPPORTED" to nativeRequest("desktop/2.8.1"),
            )

        cases.forEach { (code, request) ->
            val (response, _) = run(request)
            assertEquals(HttpStatus.FORBIDDEN.value(), response.status, "expected $code to be 403")
            assertEquals(code, response.code())
        }
    }

    /**
     * The `403`s that *do* know their platform. Following an update URL would not fix a bad token,
     * a mismatched platform or an unconfigured one, so none is offered — unlike the platform-unknown
     * pair above, where the missing header is itself what an update would supply.
     */
    @Test
    fun `a 403 that knows its platform carries no update url to send the user chasing`() {
        val cases =
            mapOf(
                "CLIENT_TOKEN_INVALID" to nativeRequest("android/2.8.1", withToken = false),
                "CLIENT_PLATFORM_MISMATCH" to
                    MockHttpServletRequest("GET", "/api/groups").apply {
                        addHeader(ClientVersionFilter.VERSION_HEADER, "web/2.8.1")
                    },
                "CLIENT_PLATFORM_UNSUPPORTED" to nativeRequest("desktop/2.8.1"),
            )

        cases.forEach { (code, request) ->
            val (response, _) = run(request)
            assertEquals(code, response.code())
            assertNull(mapper.readTree(response.contentAsString).get("updateUrl"), "$code offered a url")
        }
    }

    // --- kill switch --------------------------------------------------------

    /**
     * Lowering `min-supported` cannot rescue a botched build-secret rotation — the token check runs
     * before the floor is even consulted. This key is the only lever that can, short of a redeploy.
     */
    @Test
    fun `the redis kill switch stops enforcement outright`() {
        val disabled = store(redisValues = mapOf(enabledKey to "false")).also { it.refreshFromRedis() }

        // A bad build token, i.e. precisely what lowering the floor could not have rescued.
        val (_, chain) = run(nativeRequest("android/1.0.0", withToken = false), policyStore = disabled)

        assertTrue(chain.proceeded)
    }

    /** A fumbled value has to resolve towards "off" — this key is only ever touched in a panic. */
    @Test
    fun `an unrecognised kill switch value disables rather than reverting to config`() {
        val fumbled = store(redisValues = mapOf(enabledKey to "flase")).also { it.refreshFromRedis() }

        val (_, chain) = run(nativeRequest("android/1.0.0"), policyStore = fumbled)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `an affirmative kill switch value leaves config in charge`() {
        val on = store(redisValues = mapOf(enabledKey to "true")).also { it.refreshFromRedis() }

        val (response, chain) = run(nativeRequest("android/1.0.0"), policyStore = on)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_UNSUPPORTED", response.code())
    }

    // --- metrics ------------------------------------------------------------

    @Test
    fun `outcomes are counted and tagged by platform`() {
        run(nativeRequest("android/3.0.0"))
        run(nativeRequest("android/1.0.0"))
        run(MockHttpServletRequest("GET", "/api/groups"))

        assertEquals(1, counted("pass", "android"))
        assertEquals(1, counted("version_unsupported", "android"))
        assertEquals(1, counted("version_missing", "unknown"))
    }

    /**
     * The reason rollout step 1 is worth running: with the gate off the counter already says who
     * *would* be blocked, so the decision to flip it rests on evidence rather than on DEBUG logs.
     */
    @Test
    fun `requests are still evaluated and counted while the gate is disabled`() {
        val disabled = config.copy(enabled = false)

        val (_, chain) = run(nativeRequest("android/1.0.0"), cfg = disabled)

        assertTrue(chain.proceeded)
        assertEquals(1, counted("version_unsupported", "android"))
    }

    /**
     * Advertising a newer release blocks nobody, so it does not wait on the gate being enforced.
     * Withholding it while `enabled=false` would make rollout step 1 the one phase during which a
     * client that is fine but behind is told nothing at all.
     */
    @Test
    fun `latest is still advertised while the gate is disabled`() {
        val disabled = config.copy(enabled = false)

        val (response, chain) = run(nativeRequest("android/2.8.1"), cfg = disabled)

        assertTrue(chain.proceeded)
        assertEquals("3.0.0", response.getHeader(ClientVersionFilter.LATEST_VERSION_HEADER))
    }

    // --- scope --------------------------------------------------------------

    @Test
    fun `the websocket handshake is gated and reads both values from query parameters`() {
        val version = "android/2.8.1"
        val request =
            MockHttpServletRequest("GET", "/ws/group").apply {
                addParameter("client_version", version)
                addParameter("client_token", token("android|2.8.1"))
            }

        val (_, chain) = run(request)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `an old client cannot slip past by going straight to the websocket`() {
        val request =
            MockHttpServletRequest("GET", "/ws/group").apply {
                addParameter("client_version", "android/1.0.0")
                addParameter("client_token", token("android|1.0.0"))
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_UNSUPPORTED", response.code())
    }

    @Test
    fun `query parameters are ignored outside the websocket handshake paths`() {
        val request =
            MockHttpServletRequest("GET", "/api/groups").apply {
                addParameter("client_version", "android/2.8.1")
                addParameter("client_token", token("android|2.8.1"))
            }

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_MISSING", response.code())
    }

    @Test
    fun `paths outside the API and websocket namespaces are untouched`() {
        listOf("/actuator/health", "/actuator/health/liveness", "/v3/api-docs", "/swagger-ui.html", "/")
            .forEach {
                val (_, chain) = run(MockHttpServletRequest("GET", it))
                assertTrue(chain.proceeded, "expected $it to pass ungated")
            }
    }

    @Test
    fun `the app version endpoint is never gated`() {
        val (_, chain) = run(MockHttpServletRequest("GET", "/api/app-version"))

        assertTrue(chain.proceeded)
    }

    @Test
    fun `a path that merely starts with an exempt one is still gated`() {
        val (response, chain) = run(MockHttpServletRequest("GET", "/api/app-version-evil"))

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_MISSING", response.code())
    }

    @Test
    fun `CORS preflights pass, since they carry no custom headers`() {
        val request =
            MockHttpServletRequest("OPTIONS", "/api/groups").apply {
                addHeader("Access-Control-Request-Method", "GET")
            }

        val (_, chain) = run(request)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `a bare OPTIONS request is still gated`() {
        val (response, chain) = run(MockHttpServletRequest("OPTIONS", "/api/groups"))

        assertFalse(chain.proceeded)
        assertEquals("CLIENT_VERSION_MISSING", response.code())
    }

    @Test
    fun `everything passes while the gate is disabled`() {
        val disabled = config.copy(enabled = false)

        val (_, chain) = run(MockHttpServletRequest("GET", "/api/groups"), cfg = disabled)

        assertTrue(chain.proceeded)
    }
}
