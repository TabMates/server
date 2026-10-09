package de.tabmates.server.groups.api.websocket

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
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
import de.tabmates.server.groups.api.dto.ws.RemovedFromGroupDto
import de.tabmates.server.groups.api.mappers.toRecurringSeriesDto
import de.tabmates.server.groups.api.mappers.toTabEntry
import de.tabmates.server.groups.api.mappers.toTabEntryDto
import de.tabmates.server.groups.domain.event.ActivityRecordedEvent
import de.tabmates.server.groups.domain.event.GroupCreatedEvent
import de.tabmates.server.groups.domain.event.GroupMetadataChangedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantJoinedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantLeftEvent
import de.tabmates.server.groups.domain.event.RecurringSeriesChangedEvent
import de.tabmates.server.groups.domain.event.TabEntryDeletedEvent
import de.tabmates.server.groups.domain.event.TabEntryMaterializedEvent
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
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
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

    /**
     * Completed writes keyed by (sender, request id), so a client that retries a write whose ack it
     * never saw gets the same ack back instead of a second write. Creates are already idempotent on
     * the entity id, but updates are not: replaying one would append a duplicate `group_activity`
     * row the client can never be told to retract, and fire a second push notification.
     *
     * Keyed by user as well as request id so one session cannot replay another's id. In memory like
     * every other map here — this handler already assumes a single instance.
     */
    private val completedRequests = ConcurrentHashMap<RequestKey, CompletedRequest>()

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

        // Sends come from three thread pools already — the container thread handling an inbound
        // frame, the scheduled pinger, and the AFTER_COMMIT event listeners — and the ack adds a
        // fourth. WebSocketSession.sendMessage is not thread-safe, and an interleaved partial write
        // would drop exactly the ack the client is now waiting on.
        val userSession =
            UserSession(
                userId = userId,
                session =
                    ConcurrentWebSocketSessionDecorator(
                        session,
                        SEND_TIME_LIMIT_MS,
                        SEND_BUFFER_SIZE_LIMIT_BYTES,
                    ),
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

        logger.debug("WebSocket connection established for user $userId with session ${session.id}")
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

                // Dropped only once the user is fully disconnected, and only after the loop above
                // has read it. Kept across a reconnect it would leak one set per user ever seen,
                // and — worse — hand the next session a membership view built at some earlier
                // login, which is what silently swallowed writes after a re-auth.
                if (!userToSessions.containsKey(userSession.userId)) {
                    userGroupIds.remove(userSession.userId)
                }

                logger.debug(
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
        // Resolved before anything is sent, including the two pre-parse rejections below. The
        // container hands us the raw session, but every send has to go through the registered
        // ConcurrentWebSocketSessionDecorator — the pinger and the AFTER_COMMIT listeners can be
        // writing to this same socket, and a raw send interleaves with theirs.
        val userSession =
            connectionLock.read {
                sessions[session.id] ?: return
            }

        if (message.payloadLength > MAX_INCOMING_MESSAGE_BYTES) {
            logger.warn(
                "Oversized message (${message.payloadLength} bytes) from session ${session.id}; closing",
            )
            // Raised before the envelope is parsed, so it cannot carry a requestId — see the
            // uncorrelated-error rule in AGENTS.md.
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "MESSAGE_TOO_LARGE",
                        message = "Message payload exceeds the maximum allowed size",
                        retryable = false,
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
                // Also pre-parse, so also uncorrelated: backpressure on the session, not a verdict
                // on any one write. The client keeps every pending row and retries.
                sendError(
                    session = userSession.session,
                    error =
                        ErrorDto(
                            code = "RATE_LIMITED",
                            message = "Too many messages, please slow down",
                            retryable = true,
                        ),
                )
                return
            }
            timestamps.addLast(now)
        }

        logger.debug("Received message: ${message.payload} from session: ${session.id}")

        // Hoisted out of the try so every catch below can correlate its error with the write that
        // caused it. Stays null only when the envelope itself failed to parse, which is the one
        // case where there is no id to read.
        var requestId: String? = null
        try {
            val webSocketMessage =
                objectMapper.readValue(
                    message.payload,
                    IncomingWebSocketMessage::class.java,
                )
            // Validated before it is used, because this string is a replay-cache key. A blank id
            // collides with every other blank one from the same user: the second write would be
            // answered with the first one's ack and never happen — a silently lost write, the
            // exact failure the ack exists to prevent. An unbounded one lets a client pin
            // MAX_COMPLETED_REQUESTS * its own length in memory. Refused like a missing id, and
            // uncorrelated for the same reason: there is no usable id to echo.
            if (webSocketMessage.requestId.isBlank() ||
                webSocketMessage.requestId.length > MAX_REQUEST_ID_LENGTH
            ) {
                logger.warn("Rejected message with an unusable requestId from session ${session.id}")
                sendError(
                    session = userSession.session,
                    error =
                        ErrorDto(
                            code = "INVALID_JSON",
                            message = "Incoming JSON or UUID is invalid",
                            retryable = false,
                        ),
                )
                return
            }

            requestId = webSocketMessage.requestId
            when (webSocketMessage.type) {
                IncomingWebSocketMessageType.NEW_TAB_ENTRY -> {
                    val newTabEntryDto =
                        objectMapper.readValue(
                            webSocketMessage.payload,
                            NewTabEntryDto::class.java,
                        )
                    handleNewTabEntry(
                        dto = newTabEntryDto,
                        session = userSession.session,
                        senderId = userSession.userId,
                        requestId = webSocketMessage.requestId,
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
                        requestId = webSocketMessage.requestId,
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
                        retryable = false,
                    ),
                requestId = requestId,
            )
        } catch (e: InvalidTabEntryException) {
            logger.warn("Invalid tab entry from session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "INVALID_TAB_ENTRY",
                        message = e.message ?: "Invalid tab entry",
                        retryable = false,
                    ),
                requestId = requestId,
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
                        retryable = false,
                    ),
                requestId = requestId,
            )
        } catch (e: GroupNotFoundException) {
            logger.warn("Group not found for session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "GROUP_NOT_FOUND",
                        message = e.message ?: "Group not found",
                        retryable = false,
                    ),
                requestId = requestId,
            )
        } catch (e: GroupParticipantNotFoundException) {
            logger.warn("Group participant not found for session ${session.id}: ${e.message}")
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "GROUP_PARTICIPANT_NOT_FOUND",
                        message = e.message ?: "Group participant not found",
                        retryable = false,
                    ),
                requestId = requestId,
            )
        } catch (e: Exception) {
            // Catch-all so a failed write (e.g. a rolled-back transaction) is never silently
            // dropped. Retryable: the write did not land, and the client's own attempt budget
            // parks the row if it keeps failing.
            logger.error("Failed to handle WebSocket message from session ${session.id}", e)
            sendError(
                session = userSession.session,
                error =
                    ErrorDto(
                        code = "INTERNAL_ERROR",
                        message = "Could not process the message",
                        retryable = true,
                    ),
                requestId = requestId,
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

    /**
     * A recurring series produced an entry. Broadcast like any other new entry, but with no
     * `requestId`: nobody asked for it, so there is no request to answer.
     *
     * This is the only announcement a generated entry makes. It deliberately does not reach the
     * broker, so open group screens update live while nobody's phone buzzes at four in the morning
     * about rent they already knew was coming.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onTabEntryMaterialized(event: TabEntryMaterializedEvent) {
        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.NEW_TAB_ENTRY,
                    payload = objectMapper.writeValueAsString(event.tabEntry.toTabEntryDto()),
                ),
        )
    }

    /**
     * A schedule changed. Broadcast to the whole group with no `requestId` — schedules are managed
     * over REST, so unlike an entry write there is no socket request to answer.
     *
     * Silent in the same way a generated entry is: this never reaches the broker, so an open group
     * screen re-projects while nobody is notified that someone moved next month's rent.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onRecurringSeriesChanged(event: RecurringSeriesChangedEvent) {
        broadcastToGroup(
            groupId = event.groupId,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.RECURRING_SERIES_CHANGED,
                    payload = objectMapper.writeValueAsString(event.series.toRecurringSeriesDto()),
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
        // Before the prune below, so the frame is sent while this user is unambiguously still
        // routed. Someone who left on their own already knows and gets nothing.
        if (event.removedByUserId != null) {
            sendToUser(
                userId = event.userId,
                message =
                    OutgoingWebSocketMessage(
                        type = OutgoingWebSocketMessageType.REMOVED_FROM_GROUP,
                        payload =
                            objectMapper.writeValueAsString(
                                RemovedFromGroupDto(
                                    groupId = event.groupId,
                                ),
                            ),
                    ),
            )
        }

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
        requestId: String? = null,
    ) {
        sendToSession(
            session = session,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.ERROR,
                    payload = objectMapper.writeValueAsString(error),
                    requestId = requestId,
                ),
        )
    }

    /**
     * Acknowledges one write to the session that sent it. Always called *after* the group
     * broadcast, so the sender has already applied the canonical entity by the time this frame
     * lets it drop its pending write.
     */
    private fun sendAck(
        session: WebSocketSession,
        requestId: String,
        tabEntryJson: String,
    ) {
        sendToSession(
            session = session,
            message =
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.ACK,
                    payload = tabEntryJson,
                    requestId = requestId,
                ),
        )
    }

    private fun sendToSession(
        session: WebSocketSession,
        message: OutgoingWebSocketMessage,
    ) {
        val webSocketMessage = objectMapper.writeValueAsString(message)

        try {
            session.sendMessage(TextMessage(webSocketMessage))
        } catch (e: Exception) {
            // A dropped ack is not a lost write: the entry is committed, and the client re-sends
            // the same requestId, which the replay cache answers without writing again.
            logger.error("Error while sending ${message.type} to session ${session.id}", e)
        }
    }

    private fun broadcastToGroup(
        groupId: GroupId,
        message: OutgoingWebSocketMessage,
    ) {
        val tabGroupSessions =
            connectionLock.read {
                groupToSessions[groupId]?.toList().orEmpty()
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
        session: WebSocketSession,
        senderId: UserId,
        requestId: String,
    ) {
        // Reserve before authorizing: a request that already completed gets its ack back whatever
        // the sender's membership looks like now.
        if (reserveRequest(session, senderId, requestId) == RequestOutcome.ANSWERED) return
        if (!canWriteToGroup(session, senderId, dto.groupId, requestId)) {
            releaseRequest(senderId, requestId)
            return
        }

        try {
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
                            recurringSeriesId = dto.recurringSeriesId,
                            recurringOccurrenceDate = dto.recurringOccurrenceDate,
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
                            recurringSeriesId = dto.recurringSeriesId,
                            recurringOccurrenceDate = dto.recurringOccurrenceDate,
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
                            recurringSeriesId = dto.recurringSeriesId,
                            recurringOccurrenceDate = dto.recurringOccurrenceDate,
                        )
                    }
                }

            val tabEntryJson = objectMapper.writeValueAsString(savedTabEntry.toTabEntryDto())
            broadcastToGroup(
                groupId = dto.groupId,
                message =
                    OutgoingWebSocketMessage(
                        type = OutgoingWebSocketMessageType.NEW_TAB_ENTRY,
                        payload = tabEntryJson,
                    ),
            )
            sendAck(session = session, requestId = requestId, tabEntryJson = tabEntryJson)
            completeRequest(senderId, requestId, savedTabEntry.id)
        } catch (e: Throwable) {
            // The reservation must not outlive a failed write, or every retry of it answers
            // REQUEST_IN_FLIGHT until the sweep expires it. The catch chain in handleTextMessage
            // still turns this into the client's error frame.
            releaseRequest(senderId, requestId)
            throw e
        }
    }

    private fun handleUpdatedTabEntry(
        dto: NewTabEntryDto,
        session: WebSocketSession,
        senderId: UserId,
        requestId: String,
    ) {
        // Reserve before authorizing: a request that already completed gets its ack back whatever
        // the sender's membership looks like now.
        if (reserveRequest(session, senderId, requestId) == RequestOutcome.ANSWERED) return

        // Checked before the membership query, and that order is the contract: a null id is a
        // verdict on the frame itself, so it is both the more specific answer and the cheaper one.
        // Authorizing first would send two error frames for one requestId — GROUP_ACCESS_DENIED
        // from canWriteToGroup and then INVALID_JSON — for a sender who is also not a member.
        val tabEntryId = dto.id
        if (tabEntryId == null) {
            logger.warn("Received update for tab entry with null id from user $senderId")
            sendError(
                session = session,
                error =
                    ErrorDto(
                        code = "INVALID_JSON",
                        message = "Incoming JSON or UUID is invalid",
                        retryable = false,
                    ),
                requestId = requestId,
            )
            releaseRequest(senderId, requestId)
            return
        }

        if (!canWriteToGroup(session, senderId, dto.groupId, requestId)) {
            releaseRequest(senderId, requestId)
            return
        }

        try {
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

            val tabEntryJson = objectMapper.writeValueAsString(savedTabEntry.toTabEntryDto())
            broadcastToGroup(
                groupId = dto.groupId,
                message =
                    OutgoingWebSocketMessage(
                        type = OutgoingWebSocketMessageType.UPDATED_TAB_ENTRY,
                        payload = tabEntryJson,
                    ),
            )
            sendAck(session = session, requestId = requestId, tabEntryJson = tabEntryJson)
            completeRequest(senderId, requestId, savedTabEntry.id)
        } catch (e: Throwable) {
            // See handleNewTabEntry: a reservation left behind by a failed write would answer
            // every retry with REQUEST_IN_FLIGHT until the sweep expired it.
            releaseRequest(senderId, requestId)
            throw e
        }
    }

    /**
     * Whether [senderId] may write to [groupId], reporting the refusal rather than swallowing it.
     *
     * Both write handlers used to `return` here without a word, which is how a write could vanish
     * entirely: the membership view is built once per user at connect and mutated only by events,
     * so any staleness silently discarded every write to the affected group while the client — with
     * nothing to wait on — had already dropped its outbox row. A cache miss now re-reads the source
     * of truth before it counts as a rejection, and a real rejection gets an error frame.
     */
    private fun canWriteToGroup(
        session: WebSocketSession,
        senderId: UserId,
        groupId: GroupId,
        requestId: String,
    ): Boolean {
        val cached = connectionLock.read { userGroupIds[senderId] }
        if (cached != null && groupId in cached) return true

        logger.info("Membership cache miss for user $senderId on group $groupId; reloading")
        if (groupId in reloadGroupsForUser(senderId)) return true

        logger.warn("User $senderId attempted to write to group $groupId without membership")
        sendError(
            session = session,
            error =
                ErrorDto(
                    code = "GROUP_ACCESS_DENIED",
                    message = "Not a member of this group",
                    retryable = false,
                ),
            requestId = requestId,
        )
        return false
    }

    /**
     * Re-reads the user's groups and merges them into the routing view.
     *
     * **Additive on purpose.** The query runs outside the lock (it is a blocking DB call, and the
     * connect path already makes the same one on this thread pool), so its result is a snapshot
     * that may already be behind by the time the lock is taken — an `onJoinGroup` or
     * `onGroupCreated` listener that commits in between has legitimately added a group this
     * snapshot never saw. Replacing the set would then evict the new group and drop that user's
     * sessions from its broadcasts until their next write. Pruning is [onLeftGroup]'s job anyway,
     * and a membership that lingers here grants nothing: `TabEntryService` re-checks the group
     * against the writer on every call, so this map only decides routing, never authorization.
     */
    private fun reloadGroupsForUser(userId: UserId): Set<GroupId> {
        val groupIds = groupService.findGroupsByUser(userId).map { it.id }.toSet()

        connectionLock.write {
            val sessionIds = userToSessions[userId].orEmpty()

            userGroupIds.compute(userId) { _, existingGroupIds ->
                (existingGroupIds ?: ConcurrentHashMap.newKeySet())
                    .apply { addAll(groupIds) }
            }

            groupIds.forEach { groupId ->
                groupToSessions.compute(groupId) { _, existingSessions ->
                    (existingSessions ?: mutableSetOf()).apply { addAll(sessionIds) }
                }
            }
        }

        return groupIds
    }

    /**
     * Claims the request id for this thread, or answers the caller if someone already owns it.
     *
     * **The claim has to be atomic.** A read-then-write around the service call leaves a window
     * where two retries of the same id both miss and both proceed, and the two are not on the same
     * session — a reconnect re-drains the outbox on a new socket while the old socket's frame is
     * still being handled, so they land on different container threads. Both proceeding means a
     * duplicate `NEW_TAB_ENTRY` broadcast to every group member for a create, and an
     * `OptimisticLockException` surfaced as a spurious `INTERNAL_ERROR` for an update.
     *
     * A record with a null `tabEntryId` is an in-flight claim; a non-null one is a finished write.
     */
    private fun reserveRequest(
        session: WebSocketSession,
        senderId: UserId,
        requestId: String,
    ): RequestOutcome {
        val key = RequestKey(senderId, requestId)

        while (true) {
            val existing =
                completedRequests.putIfAbsent(
                    key,
                    CompletedRequest(tabEntryId = null, recordedAt = System.currentTimeMillis()),
                ) ?: return RequestOutcome.PROCEED

            val tabEntryId =
                existing.tabEntryId
                    ?: run {
                        // Still being written by the other thread. Reporting it beats staying quiet:
                        // the client keeps the pending write and the next attempt gets a real ack.
                        logger.info("Request $requestId from user $senderId is already in flight")
                        sendError(
                            session = session,
                            error =
                                ErrorDto(
                                    code = "REQUEST_IN_FLIGHT",
                                    message = "This request is already being processed",
                                    retryable = true,
                                ),
                            requestId = requestId,
                        )
                        return RequestOutcome.ANSWERED
                    }

            // Re-read rather than replay a frozen payload: the entry may have been edited by someone
            // else inside the TTL, and handing the client the version it had when the write first
            // landed would walk its local copy backwards.
            val tabEntry = tabEntryService.getTabEntry(tabEntryId)
            if (tabEntry == null) {
                // Hard-deleted out from under us. Drop the record and try to claim the id instead.
                logger.warn("Request $requestId referenced tab entry $tabEntryId, which is gone")
                completedRequests.remove(key, existing)
                continue
            }

            // A soft-deleted entry is replayed like any other, on purpose. The DTO carries
            // `deletedAt` — the same signal the sync payload uses — so the ack agrees with the
            // TAB_ENTRY_DELETED the client has already seen. Dropping the record here instead
            // would send the retry back through the write: `addSplitEntry` returns the existing
            // row on a duplicate id, so a create would re-broadcast NEW_TAB_ENTRY carrying a
            // deleted entry to the whole group, and an update would answer TAB_ENTRY_NOT_FOUND
            // for a write that did land.
            logger.info("Replaying ack for already-applied request $requestId from user $senderId")
            // The broadcast is deliberately not repeated: it went out on the first attempt, and this
            // ack carries the entity, so the retrying client is brought up to date by it alone.
            sendAck(
                session = session,
                requestId = requestId,
                tabEntryJson = objectMapper.writeValueAsString(tabEntry.toTabEntryDto()),
            )
            return RequestOutcome.ANSWERED
        }
    }

    /** Turns this thread's claim into a replayable result. Only ever called after the write commits. */
    private fun completeRequest(
        senderId: UserId,
        requestId: String,
        tabEntryId: TabEntryId,
    ) {
        completedRequests[RequestKey(senderId, requestId)] =
            CompletedRequest(
                tabEntryId = tabEntryId,
                recordedAt = System.currentTimeMillis(),
            )
    }

    /** Drops this thread's claim so a rejected or failed write stays retryable. */
    private fun releaseRequest(
        senderId: UserId,
        requestId: String,
    ) {
        val key = RequestKey(senderId, requestId)
        // Value-checked against an in-flight claim only, so this can never delete a result some
        // other thread has since completed under the same id.
        completedRequests[key]?.takeIf { it.tabEntryId == null }?.let { completedRequests.remove(key, it) }
    }

    /**
     * Bounds the replay cache. Expiry comes first; the size cap is only a backstop for a burst that
     * outruns the TTL, and evicts oldest-first so the most recent — the ones a reconnecting client
     * is most likely to retry — survive.
     */
    @Scheduled(fixedDelay = COMPLETED_REQUEST_SWEEP_INTERVAL_MS)
    fun sweepCompletedRequests() {
        sweepCompletedRequests(now = System.currentTimeMillis(), maxEntries = MAX_COMPLETED_REQUESTS)
    }

    /**
     * Both passes work off **one** snapshot. Sizing and ordering a `ConcurrentHashMap` twice would
     * mean the capacity pass ranking entries the expiry pass never saw, so a write that landed
     * mid-sweep could be ranked against a stale count and evicted while still fresh — turning a
     * retry that should have been a replay into a duplicate write. Entries added after the snapshot
     * simply wait for the next sweep. Removals are value-checked so a re-recorded id survives.
     *
     * Parameterised for the tests; the scheduled call above supplies the real clock and capacity.
     */
    internal fun sweepCompletedRequests(
        now: Long,
        maxEntries: Int,
    ) {
        val expiredBefore = now - COMPLETED_REQUEST_TTL_MS
        val snapshot = completedRequests.entries.toList()

        val (expired, live) = snapshot.partition { it.value.recordedAt < expiredBefore }
        expired.forEach { completedRequests.remove(it.key, it.value) }

        // In-flight claims are exempt from the capacity pass: evicting one would let a concurrent
        // retry of that id through and undo the whole point of claiming it. They are bounded by the
        // container's thread count anyway, and the TTL above still reaps any that somehow leaked.
        val evictable = live.filter { it.value.tabEntryId != null }
        val excess = evictable.size - maxEntries
        if (excess > 0) {
            evictable
                .sortedBy { it.value.recordedAt }
                .take(excess)
                .forEach { completedRequests.remove(it.key, it.value) }
            logger.warn("Replay cache over capacity; evicted $excess oldest entries")
        }
    }

    private fun sendToUser(
        userId: UserId,
        message: OutgoingWebSocketMessage,
    ) {
        // Copy under the lock: the stored set is a plain MutableSet mutated by connect/disconnect,
        // so iterating the live reference outside the lock can blow up mid-send. In onLeftGroup
        // that exception would skip the routing prune and keep a removed user on the group.
        val userSessions =
            connectionLock.read {
                userToSessions[userId]?.toList().orEmpty()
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

    private data class RequestKey(
        val userId: UserId,
        val requestId: String,
    )

    /** Null [tabEntryId] means the write is still in flight; non-null means it finished. */
    private data class CompletedRequest(
        val tabEntryId: TabEntryId?,
        val recordedAt: Long,
    )

    private enum class RequestOutcome {
        /** The id is ours; do the write. */
        PROCEED,

        /** Someone else owns the id and the caller has already been answered. */
        ANSWERED,
    }

    companion object {
        private const val PING_INTERVAL_MS = 30_000L
        private const val PONG_TIMEOUT_MS = 60_000L
        private const val MAX_INCOMING_MESSAGE_BYTES = 65_536 // 64 KB

        // Comfortably past a UUID, which is what the client sends; the cap only exists to keep a
        // client-controlled string out of a long-lived map unbounded.
        private const val MAX_REQUEST_ID_LENGTH = 128
        private const val RATE_LIMIT_WINDOW_MS = 60_000L // 1 minute
        private const val MAX_MESSAGES_PER_WINDOW = 30

        // Concurrent send guard. The time limit only has to outlast a slow consumer's TCP window;
        // past the buffer limit the decorator closes the session, which is the right outcome — a
        // client that far behind reconnects and re-syncs.
        private const val SEND_TIME_LIMIT_MS = 10_000
        private const val SEND_BUFFER_SIZE_LIMIT_BYTES = 512 * 1024

        // Long enough to cover a reconnect and outbox re-drain, short enough that the cache stays
        // small; a client still retrying after this gets a duplicate activity row, not a lost write.
        private const val COMPLETED_REQUEST_TTL_MS = 10 * 60 * 1000L
        private const val COMPLETED_REQUEST_SWEEP_INTERVAL_MS = 60_000L
        private const val MAX_COMPLETED_REQUESTS = 2_000
    }
}
