package de.tabmates.server.notification.api.websocket

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.service.JwtService
import de.tabmates.server.notification.api.dto.NotificationEventDto
import de.tabmates.server.notification.infra.deeplink.DeepLinkBuilder
import de.tabmates.server.notification.infra.i18n.PushContentRenderer
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.ObjectMapper
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Server-push-only stream delivering the same notification content as FCM to platforms
 * without it (Desktop/Web). Auth and keep-alive mirror [de.tabmates.server.groups]'
 * TabGroupWebSocketHandler; inbound text frames are ignored.
 */
@Component
class NotificationStreamHandler(
    private val jwtService: JwtService,
    private val objectMapper: ObjectMapper,
    private val pushContentRenderer: PushContentRenderer,
    private val deepLinkBuilder: DeepLinkBuilder,
) : TextWebSocketHandler() {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val sessions = ConcurrentHashMap<String, StreamSession>()
    private val userToSessions = ConcurrentHashMap<UserId, MutableSet<String>>()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        // Browsers cannot set headers on a WebSocket handshake, so web clients send the token
        // as an access_token query parameter instead; the header stays the primary path.
        val credentials =
            session
                .handshakeHeaders
                .getFirst(HttpHeaders.AUTHORIZATION)
                ?: session.accessTokenQueryParam()
                ?: run {
                    logger.warn("Stream session ${session.id} was closed due to missing credentials")
                    session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
                    return
                }

        if (!jwtService.validateAccessToken(credentials)) {
            logger.warn("Stream session ${session.id} was closed due to invalid or expired access token")
            session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
            return
        }

        val userId = jwtService.getUserIdFromToken(credentials)
        val tokenExpiresAt =
            jwtService.getTokenExpiration(credentials)
                ?: run {
                    logger.warn("Stream session ${session.id} was closed due to missing token expiration")
                    session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
                    return
                }

        sessions[session.id] =
            StreamSession(
                userId = userId,
                session = session,
                tokenExpiresAt = tokenExpiresAt,
                // Stream-only clients (Desktop/Web) never register a device token, so the only
                // locale signal is the handshake `lang` query param; unsupported/absent → English.
                locale = PushContentRenderer.resolveLocale(session.langQueryParam() ?: "en"),
            )
        userToSessions.compute(userId) { _, sessionIds ->
            (sessionIds ?: ConcurrentHashMap.newKeySet()).apply { add(session.id) }
        }
        logger.debug("Notification stream connected for user {} (session {})", userId, session.id)
    }

    override fun afterConnectionClosed(
        session: WebSocketSession,
        status: CloseStatus,
    ) {
        val removed = sessions.remove(session.id) ?: return
        userToSessions.computeIfPresent(removed.userId) { _, sessionIds ->
            sessionIds.remove(session.id)
            sessionIds.ifEmpty { null }
        }
    }

    override fun handlePongMessage(
        session: WebSocketSession,
        message: PongMessage,
    ) {
        sessions.computeIfPresent(session.id) { _, streamSession ->
            streamSession.copy(lastPongTimestamp = System.currentTimeMillis())
        }
    }

    fun broadcast(event: TabGroupEvent) {
        val targets = (event.recipientUserIds - event.actorId).filter { userToSessions.containsKey(it) }
        if (targets.isEmpty()) {
            return
        }

        val deepLink = deepLinkBuilder.groupDeepLink(event.groupId)
        // The frame only varies by locale, and a user may hold several sessions in different
        // languages, so render at most once per distinct locale and reuse across sessions.
        val frameByLocale = HashMap<Locale, String>()

        targets.forEach { userId ->
            userToSessions[userId]?.forEach { sessionId ->
                val streamSession = sessions[sessionId] ?: return@forEach
                val frame =
                    frameByLocale.getOrPut(streamSession.locale) {
                        val content = pushContentRenderer.render(event = event, locale = streamSession.locale)
                        objectMapper.writeValueAsString(
                            NotificationEventDto(
                                title = content.title,
                                body = content.body,
                                deepLink = deepLink,
                            ),
                        )
                    }
                try {
                    if (streamSession.session.isOpen) {
                        streamSession.session.sendMessage(TextMessage(frame))
                    }
                } catch (e: Exception) {
                    logger.error("Error while sending a notification frame to user $userId", e)
                }
            }
        }
    }

    @Scheduled(fixedDelay = PING_INTERVAL_MS)
    fun pingClients() {
        val currentTime = System.currentTimeMillis()

        sessions.values.toList().forEach { streamSession ->
            val session = streamSession.session
            try {
                when {
                    !session.isOpen -> {
                        afterConnectionClosed(session, CloseStatus.GOING_AWAY)
                    }

                    Instant.now().isAfter(streamSession.tokenExpiresAt) -> {
                        session.close(CloseStatus.POLICY_VIOLATION.withReason("Token expired"))
                    }

                    currentTime - streamSession.lastPongTimestamp > PONG_TIMEOUT_MS -> {
                        session.close(CloseStatus.GOING_AWAY.withReason("Ping timeout"))
                    }

                    else -> {
                        session.sendMessage(PingMessage())
                    }
                }
            } catch (e: Exception) {
                logger.error("Could not ping stream session ${session.id}", e)
                try {
                    session.close(CloseStatus.SERVER_ERROR.withReason("Ping error"))
                } catch (closeError: Exception) {
                    logger.error("Couldn't close stream session ${session.id}", closeError)
                }
            }
        }
    }

    private fun WebSocketSession.accessTokenQueryParam(): String? = queryParam("access_token")

    private fun WebSocketSession.langQueryParam(): String? = queryParam("lang")

    private fun WebSocketSession.queryParam(name: String): String? =
        uri
            ?.let {
                UriComponentsBuilder
                    .fromUri(it)
                    .build()
                    .queryParams
                    .getFirst(name)
            }?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }

    private data class StreamSession(
        val userId: UserId,
        val session: WebSocketSession,
        val tokenExpiresAt: Instant,
        val locale: Locale,
        val lastPongTimestamp: Long = System.currentTimeMillis(),
    )

    companion object {
        private const val PING_INTERVAL_MS = 30_000L
        private const val PONG_TIMEOUT_MS = 60_000L
    }
}
