package de.tabmates.server.api.security

import de.tabmates.server.common.service.JwtService
import de.tabmates.server.user.api.config.AllowedWebOrigins
import de.tabmates.server.user.api.config.ApiKeyFilter
import de.tabmates.server.user.api.config.ClientVersionFilter
import de.tabmates.server.user.api.config.JwtAuthFilter
import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.infra.clientversion.ClientBuildTokenVerifier
import de.tabmates.server.user.infra.clientversion.ClientVersionPolicyStore
import de.tabmates.server.user.infra.clientversion.ReleaseFeedClient
import de.tabmates.server.user.infra.config.ClientVersionConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.mockk
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig
import tools.jackson.databind.json.JsonMapper
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Guards the one assumption the whole client-version gate rests on: that `ClientVersionFilter` runs
 * **before** `ApiKeyFilter` and before Spring Security decides a caller is unauthenticated.
 *
 * Three doc comments say this ordering is load-bearing, and until this test existed nothing checked
 * it. `ClientVersionFilterTest` drives the filter in isolation, so it would keep passing while a
 * reordered `addFilterBefore` in [SecurityConfig] quietly turned every blocked client's `426` into
 * a `401` — and a `401` is a dead end, because `/api/auth/refresh` is not exempt from the gate.
 *
 * This assembles the real chain and pushes requests through it. No database, no Redis, no servlet
 * container: the collaborators that would need them are never reached on these paths.
 */
@SpringJUnitConfig(classes = [ClientVersionGateOrderingTest.GateConfig::class, SecurityConfig::class])
@TestPropertySource(properties = ["tabmates.cors.allowed-origins="])
class ClientVersionGateOrderingTest {
    @Autowired
    private lateinit var securityFilterChain: SecurityFilterChain

    /**
     * Terminates the chain with a `200`, standing in for a controller. Anything that reaches here
     * got past every filter, which is itself a meaningful assertion.
     */
    private val endOfChain =
        object : HttpServlet() {
            override fun service(
                request: ServletRequest,
                response: ServletResponse,
            ) {
                (response as HttpServletResponse).status = HttpStatus.OK.value()
            }
        }

    private fun run(request: MockHttpServletRequest): MockHttpServletResponse {
        val response = MockHttpServletResponse()
        MockFilterChain(endOfChain, *securityFilterChain.filters.toTypedArray())
            .doFilter(request, response)
        return response
    }

    /** A request with no `Authorization` and no API key — an expired session, in other words. */
    private fun unauthenticated(
        version: String?,
        withToken: Boolean = true,
    ) = MockHttpServletRequest("GET", GUARDED_PATH).apply {
        if (version != null) {
            addHeader(ClientVersionFilter.VERSION_HEADER, version)
            if (withToken) {
                addHeader(ClientVersionFilter.TOKEN_HEADER, token(version.replace('/', '|')))
            }
        }
    }

    /**
     * The control. Without it a `426` above could just as easily mean the request never reached the
     * authorization layer at all, and the test would prove nothing about ordering.
     */
    @Test
    fun `an up-to-date client with no credentials still gets 401`() {
        val response = run(unauthenticated("android/3.0.0"))

        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }

    @Test
    fun `an out-of-date client with no credentials gets 426, not 401`() {
        val response = run(unauthenticated("android/1.0.0"))

        assertEquals(HttpStatus.UPGRADE_REQUIRED.value(), response.status)
        assertTrue(response.contentAsString.contains("CLIENT_VERSION_UNSUPPORTED"))
    }

    /**
     * `ApiKeyFilter` answers `401 INVALID_API_KEY` when the key is missing. A blocked client may
     * well have neither a valid key nor a valid token, and it must still be told which problem to
     * fix — so the version verdict has to win.
     */
    @Test
    fun `the version gate outranks the api key check`() {
        val response = run(unauthenticated("android/1.0.0"))

        assertEquals(HttpStatus.UPGRADE_REQUIRED.value(), response.status)
        assertTrue(
            !response.contentAsString.contains("INVALID_API_KEY"),
            "the API key filter answered first: $response.contentAsString",
        )
    }

    @Test
    fun `a client sending no version at all is refused before any auth check`() {
        val response = run(unauthenticated(version = null))

        assertEquals(HttpStatus.FORBIDDEN.value(), response.status)
        assertTrue(response.contentAsString.contains("CLIENT_VERSION_MISSING"))
    }

    /** The exemption has to survive assembly too: this is the route a blocked client falls back to. */
    @Test
    fun `the app version endpoint stays reachable with no headers whatsoever`() {
        val response = run(MockHttpServletRequest("GET", "/api/app-version"))

        assertEquals(HttpStatus.OK.value(), response.status)
    }

    /**
     * Rollout step 1 is read through `tabmates.client_version.check`, so a `401` here would mean the
     * evidence the flip is supposed to rest on cannot be collected at all. What keeps this closed in
     * production is exposure — `TABMATES_ACTUATOR_ENDPOINTS` defaults to `health` — not authentication.
     */
    @Test
    fun `the metrics endpoint is reachable without credentials`() {
        val response = run(MockHttpServletRequest("GET", "/actuator/metrics/tabmates.client_version.check"))

        assertEquals(HttpStatus.OK.value(), response.status)
    }

    @Configuration
    @EnableWebSecurity
    class GateConfig {
        @Bean
        fun clientVersionConfig() =
            ClientVersionConfig(
                enabled = true,
                buildSecrets = SECRET,
                minSupported = "2.0.0",
                latest = "3.0.0",
                // Every platform needs one while the gate is enabled — `validate()` enforces that
                // at startup, and this context is subject to it like any other.
                updateUrls =
                    ClientPlatform.entries
                        .associate { it.wireName to "https://update.example/${it.wireName}" }
                        .toMutableMap(),
            )

        /**
         * A `StringRedisTemplate` with no connection factory is safe here: the store only touches
         * Redis from its scheduled refresh, which nothing in this context triggers, and every
         * read path resolves from config.
         */
        @Bean
        fun policyStore(config: ClientVersionConfig) =
            ClientVersionPolicyStore(config, StringRedisTemplate(), ReleaseFeedClient { null })

        @Bean
        fun allowedWebOrigins() = AllowedWebOrigins(rawOrigins = "")

        @Bean
        fun clientVersionFilter(
            config: ClientVersionConfig,
            policyStore: ClientVersionPolicyStore,
            allowedWebOrigins: AllowedWebOrigins,
        ) = ClientVersionFilter(
            config = config,
            policyStore = policyStore,
            tokenVerifier = ClientBuildTokenVerifier(config),
            allowedWebOrigins = allowedWebOrigins,
            objectMapper = JsonMapper.builder().build(),
            meterRegistry = SimpleMeterRegistry(),
        )

        @Bean
        fun apiKeyFilter(allowedWebOrigins: AllowedWebOrigins) = ApiKeyFilter("test-api-key", allowedWebOrigins)

        /**
         * Strict on purpose: none of these requests carries an `Authorization` header, so the JWT
         * service must never be consulted. If the ordering changes such that it is, this fails
         * rather than quietly passing.
         */
        @Bean
        fun jwtAuthFilter() = JwtAuthFilter(mockk<JwtService>())
    }

    private companion object {
        const val SECRET = "ordering-test-secret"
        const val GUARDED_PATH = "/api/group"

        fun token(canonical: String): String {
            val mac =
                Mac.getInstance("HmacSHA256").apply {
                    init(SecretKeySpec(SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256"))
                }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                mac.doFinal(canonical.toByteArray(Charsets.UTF_8)),
            )
        }
    }
}
