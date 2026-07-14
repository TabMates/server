package de.tabmates.server.notification.api.websocket

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.service.JwtService
import de.tabmates.server.notification.infra.deeplink.DeepLinkBuilder
import de.tabmates.server.notification.infra.i18n.PushContentRenderer
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URI
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.test.assertTrue

class NotificationStreamHandlerTest {
    private val jwtService = JwtService(Base64.Default.encode(ByteArray(32)), 15)

    private val handler =
        NotificationStreamHandler(
            jwtService = jwtService,
            objectMapper = JsonMapper.builder().build(),
            pushContentRenderer = PushContentRenderer(),
            deepLinkBuilder = DeepLinkBuilder("https://tabmates.test/"),
        )

    private val userId = UUID.randomUUID()
    private val actorId = UUID.randomUUID()
    private val token = jwtService.generateAccessToken(userId)

    private fun session(
        id: String = "s1",
        headers: HttpHeaders = HttpHeaders(),
        uri: URI = URI("ws://localhost/api/notifications/stream"),
    ): WebSocketSession {
        val session = mockk<WebSocketSession>()
        every { session.id } returns id
        every { session.handshakeHeaders } returns headers
        every { session.uri } returns uri
        every { session.isOpen } returns true
        justRun { session.sendMessage(any()) }
        justRun { session.close(any()) }
        return session
    }

    private fun event(recipients: Set<UUID>) =
        TabGroupEvent.EntryAdded(
            tabEntryId = UUID.randomUUID(),
            groupId = UUID.randomUUID(),
            groupName = "Rome Trip",
            entryKind = TabGroupEvent.EntryKind.EXPENSE,
            entryTitle = "Pizza",
            amount = BigDecimal("24.50"),
            currencyCode = "EUR",
            actorId = actorId,
            actorUsername = "Anna",
            recipientUserIds = recipients,
        )

    @Test
    fun `authenticates via Authorization header and receives a notification frame`() {
        val headers = HttpHeaders().apply { add(HttpHeaders.AUTHORIZATION, "Bearer $token") }
        val session = session(headers = headers)

        handler.afterConnectionEstablished(session)
        handler.broadcast(event(setOf(userId, actorId)))

        val frame = slot<TextMessage>()
        verify { session.sendMessage(capture(frame)) }
        assertTrue(frame.captured.payload.contains("New expense in Rome Trip"), frame.captured.payload)
        assertTrue(frame.captured.payload.contains("https://tabmates.test/groups/"), frame.captured.payload)
    }

    @Test
    fun `authenticates via access_token query parameter`() {
        val session =
            session(uri = URI("ws://localhost/api/notifications/stream?access_token=$token"))

        handler.afterConnectionEstablished(session)
        handler.broadcast(event(setOf(userId)))

        verify { session.sendMessage(any()) }
    }

    @Test
    fun `closes the session when no credentials are provided`() {
        val session = session()

        handler.afterConnectionEstablished(session)

        verify { session.close(any<CloseStatus>()) }
        verify(exactly = 0) { session.sendMessage(any()) }
    }

    @Test
    fun `the actor's own session receives nothing`() {
        val actorToken = jwtService.generateAccessToken(actorId)
        val headers = HttpHeaders().apply { add(HttpHeaders.AUTHORIZATION, "Bearer $actorToken") }
        val session = session(headers = headers)

        handler.afterConnectionEstablished(session)
        handler.broadcast(event(setOf(userId, actorId)))

        verify(exactly = 0) { session.sendMessage(any()) }
    }

    @Test
    fun `renders the frame in the locale of the handshake lang parameter`() {
        val headers = HttpHeaders().apply { add(HttpHeaders.AUTHORIZATION, "Bearer $token") }
        val session =
            session(
                headers = headers,
                uri = URI("ws://localhost/api/notifications/stream?lang=de"),
            )

        handler.afterConnectionEstablished(session)
        handler.broadcast(event(setOf(userId)))

        val frame = slot<TextMessage>()
        verify { session.sendMessage(capture(frame)) }
        assertTrue(frame.captured.payload.contains("Neue Ausgabe in Rome Trip"), frame.captured.payload)
    }

    @Test
    fun `falls back to English when no lang parameter is provided`() {
        val headers = HttpHeaders().apply { add(HttpHeaders.AUTHORIZATION, "Bearer $token") }
        val session = session(headers = headers)

        handler.afterConnectionEstablished(session)
        handler.broadcast(event(setOf(userId)))

        val frame = slot<TextMessage>()
        verify { session.sendMessage(capture(frame)) }
        assertTrue(frame.captured.payload.contains("New expense in Rome Trip"), frame.captured.payload)
    }
}
