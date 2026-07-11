package de.tabmates.server.groups.api.websocket

import de.tabmates.server.common.service.JwtService
import de.tabmates.server.groups.service.GroupService
import de.tabmates.server.groups.service.TabEntryService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.util.UUID
import kotlin.io.encoding.Base64

/**
 * Handshake authentication: Authorization header is the primary path; the access_token query
 * parameter is the fallback for browsers, which cannot set websocket handshake headers.
 */
class TabGroupWebSocketHandlerTest {
    private val jwtService = JwtService(Base64.Default.encode(ByteArray(32)), 15)
    private val handler =
        TabGroupWebSocketHandler(
            tabEntryService = mockk<TabEntryService>(relaxed = true),
            objectMapper = mockk<ObjectMapper>(relaxed = true),
            groupService =
                mockk<GroupService>(relaxed = true) {
                    every { findGroupsByUser(any()) } returns
                        emptyList()
                },
            jwtService = jwtService,
        )
    private val token = jwtService.generateAccessToken(UUID.randomUUID())

    private fun session(
        headers: HttpHeaders = HttpHeaders(),
        query: String? = null,
    ): WebSocketSession =
        mockk<WebSocketSession>(relaxed = true) {
            every { id } returns "session-1"
            every { handshakeHeaders } returns headers
            every { uri } returns URI("wss://localhost/ws/group" + (query?.let { "?$it" } ?: ""))
        }

    @Test
    fun `Authorization header establishes the session`() {
        val session = session(headers = HttpHeaders().apply { setBearerAuth(token) })

        handler.afterConnectionEstablished(session)

        verify(exactly = 0) { session.close(any<CloseStatus>()) }
    }

    @Test
    fun `access_token query parameter establishes the session`() {
        val session = session(query = "access_token=$token")

        handler.afterConnectionEstablished(session)

        verify(exactly = 0) { session.close(any<CloseStatus>()) }
    }

    @Test
    fun `missing credentials close the session`() {
        val session = session()

        handler.afterConnectionEstablished(session)

        verify { session.close(any<CloseStatus>()) }
    }

    @Test
    fun `invalid access_token query parameter closes the session`() {
        val session = session(query = "access_token=not-a-jwt")

        handler.afterConnectionEstablished(session)

        verify { session.close(any<CloseStatus>()) }
    }
}
