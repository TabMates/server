package de.tabmates.server.user.api.config

import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The x-api-key header is the auth path for native clients. Browser requests from an allowed web
 * origin skip the key entirely — it is not secret in a browser bundle. The key is never read from a
 * query parameter (browsers no longer send it; native clients send it as a header).
 */
class ApiKeyFilterTest {
    private val filter =
        ApiKeyFilter(
            apiKey = "test-api-key",
            allowedWebOrigins = AllowedWebOrigins(rawOrigins = "https://app.tabmates.de"),
        )

    private fun run(request: MockHttpServletRequest): Pair<MockHttpServletResponse, MockFilterChain> {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        return response to chain
    }

    private val MockFilterChain.proceeded: Boolean
        get() = request != null

    @Test
    fun `valid header passes on any path`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addHeader("x-api-key", "test-api-key")

        val (_, chain) = run(request)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `request from an allowed web origin passes without a key`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addHeader(HttpHeaders.ORIGIN, "https://app.tabmates.de")

        val (_, chain) = run(request)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `request from an unknown origin without a key is rejected`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addHeader(HttpHeaders.ORIGIN, "https://evil.example")

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }

    @Test
    fun `api_key query parameter is not accepted on the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter("api_key", "test-api-key")

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }

    @Test
    fun `api_key query parameter is not accepted outside the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addParameter("api_key", "test-api-key")

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }

    @Test
    fun `missing key is rejected`() {
        val request = MockHttpServletRequest("GET", "/ws/group")

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }
}
