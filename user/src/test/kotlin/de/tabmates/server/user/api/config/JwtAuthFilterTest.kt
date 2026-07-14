package de.tabmates.server.user.api.config

import de.tabmates.server.common.service.JwtService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

/**
 * The Authorization header is the primary path; the access_token query parameter is accepted only
 * on the websocket handshake, where browsers cannot set headers.
 */
class JwtAuthFilterTest {
    private val jwtService = JwtService(Base64.Default.encode(ByteArray(32)), 15)
    private val filter = JwtAuthFilter(jwtService)
    private val userId = UUID.randomUUID()
    private val token = jwtService.generateAccessToken(userId)

    @AfterEach
    fun clearContext() {
        SecurityContextHolder.clearContext()
    }

    private fun run(request: MockHttpServletRequest) {
        filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
    }

    private val authenticatedUserId: Any?
        get() = SecurityContextHolder.getContext().authentication?.principal

    @Test
    fun `valid Authorization header authenticates on any path`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer $token")

        run(request)

        assertEquals(userId, authenticatedUserId)
    }

    @Test
    fun `valid access_token query parameter authenticates on the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter("access_token", token)

        run(request)

        assertEquals(userId, authenticatedUserId)
    }

    @Test
    fun `valid access_token query parameter authenticates on the notification stream handshake path`() {
        val request = MockHttpServletRequest("GET", "/api/notifications/stream")
        request.addParameter("access_token", token)

        run(request)

        assertEquals(userId, authenticatedUserId)
    }

    @Test
    fun `access_token query parameter is ignored outside the websocket handshake path`() {
        val request = MockHttpServletRequest("GET", "/api/groups")
        request.addParameter("access_token", token)

        run(request)

        assertNull(authenticatedUserId)
    }

    @Test
    fun `invalid access_token query parameter does not authenticate`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter("access_token", "not-a-jwt")

        run(request)

        assertNull(authenticatedUserId)
    }

    @Test
    fun `refresh token in query parameter does not authenticate`() {
        val request = MockHttpServletRequest("GET", "/ws/group")
        request.addParameter(
            "access_token",
            jwtService.generateRefreshToken(userId, refreshTokenValidity = 15.minutes),
        )

        run(request)

        assertNull(authenticatedUserId)
    }
}
