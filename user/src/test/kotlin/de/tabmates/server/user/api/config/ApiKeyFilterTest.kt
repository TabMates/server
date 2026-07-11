package de.tabmates.server.user.api.config

import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The x-api-key header is the primary path; the api_key query parameter is accepted only on the
 * websocket handshake, where browsers cannot set headers.
 */
class ApiKeyFilterTest {
    private val filter = ApiKeyFilter(apiKey = "test-api-key")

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
    fun `valid api_key query parameter passes on the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter("api_key", "test-api-key")

        val (_, chain) = run(request)

        assertTrue(chain.proceeded)
    }

    @Test
    fun `api_key query parameter is rejected outside the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addParameter("api_key", "test-api-key")

        val (response, chain) = run(request)

        assertFalse(chain.proceeded)
        assertEquals(HttpStatus.UNAUTHORIZED.value(), response.status)
    }

    @Test
    fun `wrong api_key query parameter is rejected on the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter("api_key", "wrong")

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
