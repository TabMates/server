package de.tabmates.server.groups.api.websocket

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.service.JwtService
import de.tabmates.server.groups.api.dto.ws.DeleteTabEntryDto
import de.tabmates.server.groups.api.dto.ws.ErrorDto
import de.tabmates.server.groups.api.dto.ws.GroupMetadataChangedDto
import de.tabmates.server.groups.api.dto.ws.IncomingWebSocketMessage
import de.tabmates.server.groups.api.dto.ws.IncomingWebSocketMessageType
import de.tabmates.server.groups.api.dto.ws.NewTabEntryDto
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessage
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessageType
import de.tabmates.server.groups.api.mappers.toTabEntry
import de.tabmates.server.groups.api.mappers.toTabEntryDto
import de.tabmates.server.groups.domain.event.ActivityRecordedEvent
import de.tabmates.server.groups.domain.event.GroupCreatedEvent
import de.tabmates.server.groups.domain.event.GroupMetadataChangedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantJoinedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantLeftEvent
import de.tabmates.server.groups.domain.event.TabEntryDeletedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
import de.tabmates.server.groups.service.GroupService
import de.tabmates.server.groups.service.TabEntryService
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

@Component
class TabGroupWebSocketHandler(
    private val tabEntryService: TabEntryService,
    private val objectMapper: ObjectMapper,
    private val groupService: GroupService,
    private val jwtService: JwtService,
) : TextWebSocketHandler() {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val connectionLock = ReentrantReadWriteLock()

    private val sessions = ConcurrentHashMap<String, UserSession>()
    private val userToSessions = ConcurrentHashMap<UserId, MutableSet<String>>()
    private val userGroupIds = ConcurrentHashMap<UserId, MutableSet<GroupId>>()
    private val groupToSessions = ConcurrentHashMap<GroupId, MutableSet<String>>()
    private val sessionMessageTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        // Browsers cannot set headers on a WebSocket handshake, so web clients send the token
        // as an access_token query parameter instead; the header stays the primary path.
        val credentials =
            session
                .handshakeHeaders
                .getFirst(HttpHeaders.AUTHORIZATION)
                ?: session.accessTokenQueryParam()
                ?: run {
                    logger.warn("Session ${session.id} was closed due to missing credentials")
                    session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
                    return
                }

        // Validate the access token BEFORE extracting the user ID.
        // Without this check, expired or refresh tokens could establish a session.
        if (!jwtService.validateAccessToken(credentials)) {
            logger.warn("Session ${session.id} was closed due to invalid or expired access token")
            session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
            return
        }

        val userId = jwtService.getUserIdFromToken(credentials)
        val tokenExpiresAt =
            jwtService.getTokenExpiration(credentials)
                ?: run {
                    logger.warn("Session ${session.id} was closed due to missing token expiration")
                    session.close(CloseStatus.SERVER_ERROR.withReason("Authentication failed"))
                    return
                }

        val userSession =
            UserSession(
                userId = userId,
                session = session,
                tokenExpiresAt = tokenExpiresAt,
            )

        connectionLock.write {
            sessions[session.id] = userSession

            userToSessions.compute(userId) { _, existingSessions ->
                (existingSessions ?: mutableSetOf()).apply {
                    add(session.id)
                }
            }

            val groupIds =
                userGroupIds.computeIfAbsent(userId) {
                    val groupIds = groupService.findGroupsByUser(userId).map { it.id }
                    ConcurrentHashMap.newKeySet<GroupId>().apply {
                        addAll(groupIds)
                    }
                }

            groupIds.forEach { groupId ->
                groupToSessions.compute(groupId) { _, existingSessions ->
                    (existingSessions ?: mutableSetOf()).apply {
                        add(session.id)
                    }
                }
            }
        }

        logger.info("WebSocket connection established for user $userId with session ${session.id}")
    }

    override fun afterConnectionClosed(
        session: WebSocketSession,
        status: CloseStatus,
    ) {
        connectionLock.write {
            sessionMessageTimestamps.remove(session.id)
            sessions.remove(session.id)?.let { userSession ->
                userToSessions.compute(userSession.userId) { _, existingSessions ->
                    existingSessions
                        ?.apply { remove(session.id) }
                        ?.takeIf { it.isNotEmpty() }
                }

                userGroupIds[userSession.userId]?.forEach { groupId ->
                    groupToSessions.compute(groupId) { _, existingSessions ->
                        existingSessions
                            ?.apply { remove(session.id) }
                            ?.takeIf { it.isNotEmpty() }
                    }
                }

                logger.info(
                    "WebSocket connection closed for user ${userSession.userId} with session ${session.id}",
                )
            }
        }
    }

    override fun handleTransportError(
        session: WebSocketSession,
        exception: Throwable,
    ) {
        logger.error("Transport error in session ${session.id}", exception)
        try {
            session.close(CloseStatus.SERVER_ERROR.withReason("Transport error"))
        } catch (e: Exception) {
            logger.error("Couldn't close session for session ${session.id}", e)
        }
    }

    override fun handleTextMessage(
        session: WebSocketSession,
        message: TextMessage,
    ) {
        if (message.payloadLength > MAX_INCOMING_MESSAGE_BYTES) {
            logger.warn(
                "Oversized message (${message.payloadLength} bytes) from session ${session.id}; closing",
            )
            sendError(
                session = session,
                error =
                    ErrorDto(
                        code = "MESSAGE_TOO_LARGE",
                        message = "Message payload exceeds the maximum allowed size",
                    ),
            )
            return
        }

        // Per-session rate limiting
        val timestamps =
            connectionLock.read {
                sessionMessageTimestamps.computeIfAbsent(session.id) { ArrayDeque() }
            }
        val now = System.currentTimeMillis()
        synchronized(timestamps) {
            while (timestamps.firstOrNull()?.let { now - it > RATE_LIMIT_WINDOW_MS } == true) {
                timestamps.removeFirst()
            }
            if (timestamps.size >= MAX_MESSAGES_PER_WINDOW) {
                logger.warn("Session ${session.id} exceeded message rate limit")
                sendError(
                    session = session,
                    error =
                        ErrorDto(
                            code = "RATE_LIMITED",
                            message = "Too many messages, please slow down",
                        ),
                )
                return
            }
            timestamps.addLast(now)
        }

        logger.debug("Received message: ${message.payload} from session: ${session.id}")

        val userSession =
            connectionLock.read {
                sessions[session.id] ?: return
            }

        try {
            val webSocketMessage =
                objectMapper.readValue(
                    message.payload,
                    IncomingWebSocketMessage::class.java,
                )
            when (webSocketMessage.type) {
                IncomingWebSocketMessageType.NEW_TAB_ENTRY -> {
                    val newTabEntryDto =
                        objectMapper.readValue(
                            webSocketMessage.payload,
                            NewTabEntryDto::class.java,
                        )
                    handleNewTabEntry(
                        dto = newTabEntryDto,
                        senderId = userSession.userId,
                    )
                }

                IncomingWebSocketMessageType.UPDATED_TAB_ENTRY -> {
                    val newTabEntryDto =
                        objectMapper.readValue(
                            webSocketMessage.payload,
                            NewTabEntryDto::class.java,
                        )
                    handleUpdatedTabEntry(
                        dto = newTabEntryDto,
                        session = userSession.session,
                        senderId = userSession.userId,
                    )
                }
            }
        } catch (e: JacksonException) {
            logger.warn("Could not parse message ${message.payload}", e)
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "INVALID_JSON",
                        message = "Incoming JSON or UUID is invalid",
                    ),
            )
        } catch (e: InvalidTabEntryException) {
            logger.warn("Invalid tab entry from session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "INVALID_TAB_ENTRY",
                        message = e.message ?: "Invalid tab entry",
                    ),
            )
        } catch (e: TabEntryNotFoundException) {
            // Reported (not swallowed): an update/delete for an entry the server doesn't have must
            // tell the client, otherwise the optimistic local edit silently reverts on next sync.
            logger.warn("Tab entry not found for session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "TAB_ENTRY_NOT_FOUND",
                        message = e.message ?: "Tab entry not found",
                    ),
            )
        } catch (e: GroupNotFoundException) {
            logger.warn("Group not found for session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "GROUP_NOT_FOUND",
                        message = e.message ?: "Group not found",
                    ),
            )
        } catch (e: GroupParticipantNotFoundException) {
            logger.warn("Group participant not found for session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "GROUP_PARTICIPANT_NOT_FOUND",
                        message = e.message ?: "Group participant not found",
                    ),
            )
        } catch (e: Exception) {
            // Catch-all so a failed write (e.g. a rolled-back transaction) is never silently
            // dropped. Without this the client deletes its durable outbox row on send and the
            // edit reverts on restart with no error surfaced anywhere.
            logger.error("Failed to handle WebSocket message from session ${session.id}", e)
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "INTERNAL_ERROR",
                        message = "Could not process the message",
                    ),
            )
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onDeleteTabEntry(event: TabEntryDeletedEvent) {
        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.TAB_ENTRY_DELETED,
                    payload =
                        objectMapper.writeValueAsString(
                            DeleteTabEntryDto(
                                groupId = event.groupId,
                                tabEntryId = event.tabEntryId,
                            ),
                        ),
                ),
        )
    }

    // AFTER_COMMIT is not merely conventional here: the activity log is append-only and the client
    // treats every event it receives as final, so a row from a transaction that later rolls back
    // would be an entry it can never be told to remove.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onActivityRecorded(event: ActivityRecordedEvent) {
        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.ACTIVITY_EVENT,
                    payload = objectMapper.writeValueAsString(event.event),
                ),
        )
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onGroupCreated(event: GroupCreatedEvent) {
        updateGroupForUsers(
            groupId = event.groupId,
            userIds = event.participantIds,
        )
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onJoinGroup(event: GroupParticipantJoinedEvent) {
        updateGroupForUsers(
            groupId = event.groupId,
            userIds = event.userIds,
        )

        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.GROUP_METADATA_CHANGED,
                    payload =
                        objectMapper.writeValueAsString(
                            GroupMetadataChangedDto(
                                groupId = event.groupId,
                            ),
                        ),
                ),
        )
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onGroupMetadataChanged(event: GroupMetadataChangedEvent) {
        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.GROUP_METADATA_CHANGED,
                    payload =
                        objectMapper.writeValueAsString(
                            GroupMetadataChangedDto(
                                groupId = event.groupId,
                            ),
                        ),
                ),
        )
    }

    private fun updateGroupForUsers(
        groupId: GroupId,
        userIds: Set<UserId>,
    ) {
        connectionLock.write {
            userIds.forEach { userId ->
                userGroupIds.compute(userId) { _, existingGroupIds ->
                    (existingGroupIds ?: mutableSetOf()).apply {
                        add(groupId)
                    }
                }
                userToSessions[userId]?.forEach { sessionId ->
                    groupToSessions.compute(groupId) { _, existingSessions ->
                        (existingSessions ?: mutableSetOf()).apply {
                            add(sessionId)
                        }
                    }
                }
            }
        }
    }

    override fun handlePongMessage(
        session: WebSocketSession,
        message: PongMessage,
    ) {
        connectionLock.write {
            sessions.compute(session.id) { _, userSession ->
                userSession?.copy(
                    lastPongTimestamp = System.currentTimeMillis(),
                )
            }
        }
        logger.debug("Received pong from session {}", session.id)
    }

    @Scheduled(fixedDelay = PING_INTERVAL_MS)
    fun pingClients() {
        val currentTime = System.currentTimeMillis()
        val sessionsToClose = mutableMapOf<String, CloseStatus>()
        val sessionsSnapshot = connectionLock.read { sessions.toMap() }

        sessionsSnapshot.forEach { (sessionId, userSession) ->
            try {
                if (userSession.session.isOpen) {
                    if (Instant.now().isAfter(userSession.tokenExpiresAt)) {
                        logger.info("Session $sessionId closed due to expired access token")
                        sessionsToClose[sessionId] =
                            CloseStatus.POLICY_VIOLATION.withReason("Token expired")
                    } else {
                        val lastPong = userSession.lastPongTimestamp
                        if (currentTime - lastPong > PONG_TIMEOUT_MS) {
                            logger.warn("Session $sessionId timed out due to missing pong")
                            sessionsToClose[sessionId] =
                                CloseStatus.GOING_AWAY.withReason("Ping timeout")
                        } else {
                            userSession.session.sendMessage(PingMessage())
                            logger.debug("Sent ping to {}", userSession.userId)
                        }
                    }
                } else {
                    sessionsToClose[sessionId] =
                        CloseStatus.GOING_AWAY.withReason("Session no longer open")
                }
            } catch (e: Exception) {
                logger.error("Could not ping session $sessionId", e)
                sessionsToClose[sessionId] =
                    CloseStatus.SERVER_ERROR.withReason("Ping error")
            }
        }

        sessionsToClose.forEach { (sessionId, closeStatus) ->
            connectionLock.read {
                sessions[sessionId]?.session?.let { session ->
                    try {
                        session.close(closeStatus)
                    } catch (e: Exception) {
                        logger.error("Couldn't close session for session ${session.id}", e)
                    }
                }
            }
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onLeftGroup(event: GroupParticipantLeftEvent) {
        connectionLock.write {
            userGroupIds.compute(event.userId) { _, existingGroupIds ->
                existingGroupIds
                    ?.apply { remove(event.groupId) }
                    ?.takeIf { it.isNotEmpty() }
            }
            userToSessions[event.userId]?.forEach { sessionId ->
                groupToSessions.compute(event.groupId) { _, existingSessions ->
                    existingSessions
                        ?.apply { remove(sessionId) }
                        ?.takeIf { it.isNotEmpty() }
                }
            }
        }

        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.GROUP_METADATA_CHANGED,
                    payload =
                        objectMapper.writeValueAsString(
                            GroupMetadataChangedDto(
                                groupId = event.groupId,
                            ),
                        ),
                ),
        )
    }

    private fun sendError(
        session: WebSocketSession,
        error: ErrorDto,
    ) {
        val webSocketMessage =
            objectMapper.writeValueAsString(
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.ERROR,
                    payload = objectMapper.writeValueAsString(error),
                ),
            )

        try {
            session.sendMessage(TextMessage(webSocketMessage))
        } catch (e: Exception) {
            logger.error("Error while sending error message to session ${session.id}", e)
        }
    }

    private fun broadcastToGroup(
        groupId: GroupId,
        message: OutgoingWebSocketMessage,
    ) {
        val tabGroupSessions =
            connectionLock.read {
                groupToSessions[groupId] ?: emptySet()
            }
        tabGroupSessions.forEach { sessionId ->
            val userSession =
                connectionLock.read {
                    sessions[sessionId] ?: return@forEach
                }
            sendToUser(
                userId = userSession.userId,
                message = message,
            )
        }
    }

    private fun handleNewTabEntry(
        dto: NewTabEntryDto,
        senderId: UserId,
    ) {
        val userGroupIds = connectionLock.read { this.userGroupIds[senderId] } ?: return

        if (dto.groupId !in userGroupIds) {
            return
        }

        val savedTabEntry =
            when (dto) {
                is NewTabEntryDto.Expense -> {
                    tabEntryService.addExpense(
                        groupId = dto.groupId,
                        creatorId = senderId,
                        paidByUserId = dto.paidByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                        splits = dto.splits.map { it.toTabEntry() },
                        tabEntryId = dto.id,
                    )
                }

                is NewTabEntryDto.Income -> {
                    tabEntryService.addIncome(
                        groupId = dto.groupId,
                        creatorId = senderId,
                        paidByUserId = dto.paidByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                        splits = dto.splits.map { it.toTabEntry() },
                        tabEntryId = dto.id,
                    )
                }

                is NewTabEntryDto.Settlement -> {
                    tabEntryService.addSettlement(
                        groupId = dto.groupId,
                        creatorId = senderId,
                        paidByUserId = dto.paidByUserId,
                        receivedByUserId = dto.receivedByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                        tabEntryId = dto.id,
                    )
                }
            }

        broadcastToGroup(
            groupId = dto.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.NEW_TAB_ENTRY,
                    payload = objectMapper.writeValueAsString(savedTabEntry.toTabEntryDto()),
                ),
        )
    }

    private fun handleUpdatedTabEntry(
        dto: NewTabEntryDto,
        session: WebSocketSession,
        senderId: UserId,
    ) {
        val userGroupIds = connectionLock.read { this.userGroupIds[senderId] } ?: return

        if (dto.groupId !in userGroupIds) {
            return
        }

        val tabEntryId = dto.id
        if (tabEntryId == null) {
            logger.warn("Received update for tab entry with null id from user $senderId")
            sendError(
                session = session,
                error =
                    ErrorDto(
                        code = "INVALID_JSON",
                        message = "Incoming JSON or UUID is invalid",
                    ),
            )
            return
        }

        val savedTabEntry =
            when (dto) {
                is NewTabEntryDto.Expense -> {
                    tabEntryService.updateExpense(
                        tabEntryId = tabEntryId,
                        modifiedByUserId = senderId,
                        paidByUserId = dto.paidByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                        splits = dto.splits.map { it.toTabEntry() },
                    )
                }

                is NewTabEntryDto.Income -> {
                    tabEntryService.updateIncome(
                        tabEntryId = tabEntryId,
                        modifiedByUserId = senderId,
                        paidByUserId = dto.paidByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                        splits = dto.splits.map { it.toTabEntry() },
                    )
                }

                is NewTabEntryDto.Settlement -> {
                    tabEntryService.updateSettlement(
                        tabEntryId = tabEntryId,
                        modifiedByUserId = senderId,
                        paidByUserId = dto.paidByUserId,
                        receivedByUserId = dto.receivedByUserId,
                        title = dto.title,
                        description = dto.description,
                        amount = dto.amount,
                        currency = dto.currency,
                        exchangeRate = dto.exchangeRate,
                        entryDate = dto.entryDate,
                    )
                }
            }

        broadcastToGroup(
            groupId = dto.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.UPDATED_TAB_ENTRY,
                    payload = objectMapper.writeValueAsString(savedTabEntry.toTabEntryDto()),
                ),
        )
    }

    private fun sendToUser(
        userId: UserId,
        message: OutgoingWebSocketMessage,
    ) {
        val userSessions =
            connectionLock.read {
                userToSessions[userId] ?: emptySet()
            }
        userSessions.forEach { sessionId ->
            val userSession =
                connectionLock.read {
                    sessions[sessionId] ?: return@forEach
                }
            if (userSession.session.isOpen) {
                try {
                    val messageJson = objectMapper.writeValueAsString(message)
                    userSession.session.sendMessage(TextMessage(messageJson))
                    logger.debug("Sent message to user {}: {}", userId, messageJson)
                } catch (e: Exception) {
                    logger.error("Error while sending a message to user $userId", e)
                }
            }
        }
    }

    private fun WebSocketSession.accessTokenQueryParam(): String? =
        uri
            ?.let {
                UriComponentsBuilder
                    .fromUri(it)
                    .build()
                    .queryParams
                    .getFirst("access_token")
            }?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }

    private data class UserSession(
        val userId: UserId,
        val session: WebSocketSession,
        val tokenExpiresAt: Instant,
        val lastPongTimestamp: Long = System.currentTimeMillis(),
    )

    companion object {
        private const val PING_INTERVAL_MS = 30_000L
        private const val PONG_TIMEOUT_MS = 60_000L
        private const val MAX_INCOMING_MESSAGE_BYTES = 65_536 // 64 KB
        private const val RATE_LIMIT_WINDOW_MS = 60_000L // 1 minute
        private const val MAX_MESSAGES_PER_WINDOW = 30
    }
}
