package de.tabmates.server.groups.api.websocket

import de.tabmates.server.common.service.JwtService
import de.tabmates.server.groups.api.dto.ws.ErrorDto
import de.tabmates.server.groups.api.dto.ws.IncomingWebSocketMessage
import de.tabmates.server.groups.api.dto.ws.IncomingWebSocketMessageType
import de.tabmates.server.groups.api.dto.ws.NewTabEntryDto
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessage
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessageType
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.model.Group
import de.tabmates.server.groups.domain.model.GroupParticipant
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.service.GroupService
import de.tabmates.server.groups.service.TabEntryService
import io.mockk.MockKMatcherScope
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ack contract: every write carries a `requestId`, and gets back an `ACK` the client can wait
 * on before dropping its durable outbox row, errors it can attribute to the write that caused
 * them, and a replay that acknowledges a retry without writing twice.
 */
class TabGroupWebSocketAckTest {
    private val jwtService = JwtService(Base64.Default.encode(ByteArray(32)), 15)
    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()

    private val userId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val entryId = UUID.randomUUID()
    private val receiverId = UUID.randomUUID()

    private val tabEntryService = mockk<TabEntryService>()
    private val groupService = mockk<GroupService>()
    private val handler =
        TabGroupWebSocketHandler(
            tabEntryService = tabEntryService,
            objectMapper = mapper,
            groupService = groupService,
            jwtService = jwtService,
        )

    private val sentFrames = mutableListOf<TextMessage>()
    private val session = session(userId, "session-1", sentFrames)

    @BeforeEach
    fun connect() {
        every { groupService.findGroupsByUser(userId) } returns listOf(group())
        handler.afterConnectionEstablished(session)
        sentFrames.clear()
    }

    @Test
    fun `a create carrying a requestId is acked after the broadcast`() {
        stubCreate()

        send(requestId = "req-1")

        val frames = outgoing()
        // Order is the contract: the client drops its pending write on the ack, so the canonical
        // entity has to have reached it first.
        assertEquals(
            listOf(OutgoingWebSocketMessageType.NEW_TAB_ENTRY, OutgoingWebSocketMessageType.ACK),
            frames.map { it.type },
        )
        assertNull(frames[0].requestId, "broadcasts must stay uncorrelated")
        assertEquals("req-1", frames[1].requestId)
        assertEquals(frames[0].payload, frames[1].payload)
    }

    @Test
    fun `an envelope without a requestId is refused, not written`() {
        stubCreate()

        handler.handleMessage(
            session,
            TextMessage("""{"type":"NEW_TAB_ENTRY","payload":"{}"}"""),
        )

        val error = outgoing().single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        // Nothing to correlate against: the id we would have echoed is the one that is missing.
        assertNull(error.requestId)
        assertEquals("INVALID_JSON", mapper.readValue(error.payload, ErrorDto::class.java).code)
        verify(exactly = 0) { anyAddSettlement() }
    }

    @Test
    fun `a replayed requestId is acked again without writing or broadcasting twice`() {
        stubCreate()

        send(requestId = "req-1")
        send(requestId = "req-1")

        verify(exactly = 1) {
            anyAddSettlement()
        }
        val frames = outgoing()
        assertEquals(1, frames.count { it.type == OutgoingWebSocketMessageType.NEW_TAB_ENTRY })
        val acks = frames.filter { it.type == OutgoingWebSocketMessageType.ACK }
        assertEquals(2, acks.size)
        // The replayed ack carries the entity, so a client that missed the original broadcast is
        // still brought fully up to date by this one frame.
        assertEquals(acks[0].payload, acks[1].payload)
    }

    @Test
    fun `a replayed update is acked without applying the update twice`() {
        // Updates are the reason this cache exists: unlike creates they are not idempotent on the
        // entity id, so a second application appends a history row, an append-only group_activity
        // row the client can never be told to retract, and a second push notification.
        stubUpdate()

        send(requestId = "req-1", type = IncomingWebSocketMessageType.UPDATED_TAB_ENTRY)
        send(requestId = "req-1", type = IncomingWebSocketMessageType.UPDATED_TAB_ENTRY)

        verify(exactly = 1) { anyUpdateSettlement() }
        val frames = outgoing()
        assertEquals(1, frames.count { it.type == OutgoingWebSocketMessageType.UPDATED_TAB_ENTRY })
        assertEquals(2, frames.count { it.type == OutgoingWebSocketMessageType.ACK })
    }

    @Test
    fun `a replayed ack reflects the entry's current state, not the state it had when it landed`() {
        // Someone else may have edited the entry inside the replay window. Handing back a frozen
        // copy would walk the retrying client's local row backwards.
        stubCreate()
        send(requestId = "req-1")
        every { tabEntryService.getTabEntry(entryId) } returns settlement(title = "Edited by someone else")

        send(requestId = "req-1")

        val lastAck = outgoing().last { it.type == OutgoingWebSocketMessageType.ACK }
        assertTrue(lastAck.payload.contains("Edited by someone else"), lastAck.payload)
    }

    @Test
    fun `a retry arriving while the first attempt is still in flight is refused, not written twice`() {
        // The two attempts are not on one socket: a reconnect re-drains the outbox on a new session
        // while the old session's frame is still being handled, so they land on different container
        // threads. Re-entering from inside the service call reproduces that window deterministically.
        val secondFrames = mutableListOf<TextMessage>()
        val secondSession = session(userId, "session-2", secondFrames)
        handler.afterConnectionEstablished(secondSession)
        secondFrames.clear()
        every { tabEntryService.getTabEntry(entryId) } returns settlement()
        every { anyAddSettlement() } answers {
            handler.handleMessage(secondSession, TextMessage(envelope(requestId = "req-1")))
            settlement()
        }

        send(requestId = "req-1")

        verify(exactly = 1) { anyAddSettlement() }
        val error = outgoing(secondFrames).first { it.type == OutgoingWebSocketMessageType.ERROR }
        assertEquals("req-1", error.requestId)
        val body = mapper.readValue(error.payload, ErrorDto::class.java)
        assertEquals("REQUEST_IN_FLIGHT", body.code)
        assertTrue(body.retryable)
    }

    @Test
    fun `a refused write releases its claim so the same requestId can be retried`() {
        val outsiderId = UUID.randomUUID()
        every { groupService.findGroupsByUser(outsiderId) } returns emptyList()
        val outsiderFrames = mutableListOf<TextMessage>()
        val outsiderSession = session(outsiderId, "session-5", outsiderFrames)
        handler.afterConnectionEstablished(outsiderSession)
        handler.handleMessage(outsiderSession, TextMessage(envelope(requestId = "req-1")))

        // They are added to the group and the client re-drains the same pending write.
        every { groupService.findGroupsByUser(outsiderId) } returns listOf(group())
        stubCreate()
        outsiderFrames.clear()
        handler.handleMessage(outsiderSession, TextMessage(envelope(requestId = "req-1")))

        val types = outgoing(outsiderFrames).map { it.type }
        assertTrue(OutgoingWebSocketMessageType.ACK in types, "a released claim must be retryable, got $types")
    }

    @Test
    fun `a replay whose entry has since vanished falls through to a fresh write`() {
        stubCreate()
        send(requestId = "req-1")
        every { tabEntryService.getTabEntry(entryId) } returns null

        send(requestId = "req-1")

        verify(exactly = 2) { anyAddSettlement() }
    }

    @Test
    fun `a replay whose entry was deleted meanwhile is acked with the deletion, not re-written`() {
        // The originator has already seen TAB_ENTRY_DELETED. The ack carries `deletedAt`, so it
        // agrees with that broadcast; re-entering the write instead would re-broadcast
        // NEW_TAB_ENTRY for a deleted entry to the whole group.
        stubCreate()
        send(requestId = "req-1")
        every { tabEntryService.getTabEntry(entryId) } returns settlement(deletedAt = Instant.EPOCH)

        send(requestId = "req-1")

        verify(exactly = 1) { anyAddSettlement() }
        val frames = outgoing()
        assertEquals(1, frames.count { it.type == OutgoingWebSocketMessageType.NEW_TAB_ENTRY })
        val lastAck = frames.last { it.type == OutgoingWebSocketMessageType.ACK }
        assertTrue(lastAck.payload.contains("deletedAt"), lastAck.payload)
    }

    @Test
    fun `a blank requestId is refused, not used as a cache key`() {
        // Blank ids all collide on one key, so the second write would be answered with the first
        // one's ack and never happen — a lost write, which is what the ack exists to prevent.
        stubCreate()

        send(requestId = " ")

        val error = outgoing().single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        assertNull(error.requestId)
        assertEquals("INVALID_JSON", mapper.readValue(error.payload, ErrorDto::class.java).code)
        verify(exactly = 0) { anyAddSettlement() }
    }

    @Test
    fun `an oversized requestId is refused, not kept in the replay cache`() {
        stubCreate()

        send(requestId = "r".repeat(129))

        val error = outgoing().single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        assertEquals("INVALID_JSON", mapper.readValue(error.payload, ErrorDto::class.java).code)
        verify(exactly = 0) { anyAddSettlement() }
    }

    @Test
    fun `an update with a null id is refused once, before the membership check`() {
        // Both refusals used to fire for one requestId: GROUP_ACCESS_DENIED from the authorization
        // check, then INVALID_JSON. The client would see its write both denied and malformed.
        val outsiderId = UUID.randomUUID()
        every { groupService.findGroupsByUser(outsiderId) } returns emptyList()
        val outsiderFrames = mutableListOf<TextMessage>()
        val outsiderSession = session(outsiderId, "session-6", outsiderFrames)
        handler.afterConnectionEstablished(outsiderSession)
        outsiderFrames.clear()

        handler.handleMessage(
            outsiderSession,
            TextMessage(
                mapper.writeValueAsString(
                    IncomingWebSocketMessage(
                        type = IncomingWebSocketMessageType.UPDATED_TAB_ENTRY,
                        payload = mapper.writeValueAsString(newSettlementDto(id = null)),
                        requestId = "req-1",
                    ),
                ),
            ),
        )

        val error = outgoing(outsiderFrames).single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        assertEquals("req-1", error.requestId)
        assertEquals("INVALID_JSON", mapper.readValue(error.payload, ErrorDto::class.java).code)
    }

    @Test
    fun `a message from an unregistered session is answered on nothing`() {
        // The pre-parse rejections used to reply on the raw session the container hands in, which
        // bypasses the ConcurrentWebSocketSessionDecorator the pinger and the AFTER_COMMIT
        // listeners write through. Resolving the registered session first is what closed that, and
        // it means a session we never authenticated gets no reply at all.
        val strangerFrames = mutableListOf<TextMessage>()
        val strangerSession = session(UUID.randomUUID(), "session-unknown", strangerFrames)

        handler.handleMessage(strangerSession, TextMessage("x".repeat(70_000)))
        handler.handleMessage(strangerSession, TextMessage(envelope(requestId = "req-1")))

        assertTrue(strangerFrames.isEmpty(), "got ${strangerFrames.size} frames")
    }

    @Test
    fun `exceeding the rate limit is reported as a retryable, uncorrelated error`() {
        stubCreate()
        repeat(MAX_MESSAGES_PER_WINDOW) { send(requestId = "req-$it") }
        sentFrames.clear()

        send(requestId = "over-the-limit")

        val error = outgoing().single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        val body = mapper.readValue(error.payload, ErrorDto::class.java)
        assertEquals("RATE_LIMITED", body.code)
        assertTrue(body.retryable)
        // Backpressure on the session, not a verdict on this write — the client keeps the row.
        assertNull(error.requestId)
    }

    @Test
    fun `the sweep leaves fresh entries alone`() {
        // The regression that matters: an over-eager sweep turns every retry back into a duplicate
        // write, and does it silently.
        stubCreate()
        send(requestId = "req-1")

        handler.sweepCompletedRequests(now = System.currentTimeMillis(), maxEntries = MANY)
        send(requestId = "req-1")

        verify(exactly = 1) { anyAddSettlement() }
    }

    @Test
    fun `the sweep expires entries past the TTL`() {
        stubCreate()
        send(requestId = "req-1")

        handler.sweepCompletedRequests(now = System.currentTimeMillis() + WELL_PAST_TTL_MS, maxEntries = MANY)
        send(requestId = "req-1")

        verify(exactly = 2) { anyAddSettlement() }
    }

    @Test
    fun `the sweep enforces the capacity cap`() {
        stubCreate()
        send(requestId = "req-1")
        send(requestId = "req-2")

        handler.sweepCompletedRequests(now = System.currentTimeMillis(), maxEntries = 1)
        send(requestId = "req-1")
        send(requestId = "req-2")

        // Two original writes, plus one from whichever request lost its cache entry to the cap.
        verify(exactly = 3) { anyAddSettlement() }
    }

    @Test
    fun `the same requestId from a different user is not deduped`() {
        stubCreate()
        val otherUserId = UUID.randomUUID()
        every { groupService.findGroupsByUser(otherUserId) } returns listOf(group())
        val otherSession = session(otherUserId, "session-2", mutableListOf())
        handler.afterConnectionEstablished(otherSession)

        send(requestId = "req-1")
        handler.handleMessage(otherSession, TextMessage(envelope(requestId = "req-1")))

        verify(exactly = 2) {
            anyAddSettlement()
        }
    }

    @Test
    fun `a rejected write reports the requestId and is not cached as done`() {
        every {
            anyAddSettlement()
        } throws InvalidTabEntryException("amount must be greater than zero")

        send(requestId = "req-1")

        val error = outgoing().single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        assertEquals("req-1", error.requestId)
        val body = mapper.readValue(error.payload, ErrorDto::class.java)
        assertEquals("INVALID_TAB_ENTRY", body.code)
        assertFalse(body.retryable)

        // A failure must stay retryable: the same id has to reach the service again.
        stubCreate()
        send(requestId = "req-1")
        assertTrue(outgoing().any { it.type == OutgoingWebSocketMessageType.ACK })
    }

    @Test
    fun `a group missing from the session cache is reloaded instead of dropping the write`() {
        // Reconnect with an empty membership view, then let the group appear — the state a stale
        // cache leaves behind, which used to swallow every write to that group in silence.
        val staleUserId = UUID.randomUUID()
        every { groupService.findGroupsByUser(staleUserId) } returns emptyList()
        val staleFrames = mutableListOf<TextMessage>()
        val staleSession = session(staleUserId, "session-3", staleFrames)
        handler.afterConnectionEstablished(staleSession)
        staleFrames.clear()

        every { groupService.findGroupsByUser(staleUserId) } returns listOf(group())
        stubCreate()
        handler.handleMessage(staleSession, TextMessage(envelope(requestId = "req-1")))

        val types = outgoing(staleFrames).map { it.type }
        assertTrue(
            OutgoingWebSocketMessageType.ACK in types,
            "expected the reloaded write to be acked, got $types",
        )
    }

    @Test
    fun `a write to a group the user is not in is refused, never dropped silently`() {
        val outsiderId = UUID.randomUUID()
        every { groupService.findGroupsByUser(outsiderId) } returns emptyList()
        val outsiderFrames = mutableListOf<TextMessage>()
        val outsiderSession = session(outsiderId, "session-4", outsiderFrames)
        handler.afterConnectionEstablished(outsiderSession)
        outsiderFrames.clear()

        handler.handleMessage(outsiderSession, TextMessage(envelope(requestId = "req-1")))

        val error = outgoing(outsiderFrames).single()
        assertEquals(OutgoingWebSocketMessageType.ERROR, error.type)
        assertEquals("req-1", error.requestId)
        assertEquals("GROUP_ACCESS_DENIED", mapper.readValue(error.payload, ErrorDto::class.java).code)
        verify(exactly = 0) {
            anyAddSettlement()
        }
    }

    private fun send(
        requestId: String,
        type: IncomingWebSocketMessageType = IncomingWebSocketMessageType.NEW_TAB_ENTRY,
    ) {
        handler.handleMessage(session, TextMessage(envelope(requestId, type)))
    }

    private fun envelope(
        requestId: String,
        type: IncomingWebSocketMessageType = IncomingWebSocketMessageType.NEW_TAB_ENTRY,
    ): String =
        mapper.writeValueAsString(
            IncomingWebSocketMessage(
                type = type,
                payload = mapper.writeValueAsString(newSettlementDto()),
                requestId = requestId,
            ),
        )

    private fun outgoing(frames: List<TextMessage> = sentFrames): List<OutgoingWebSocketMessage> =
        frames.map { mapper.readValue(it.payload, OutgoingWebSocketMessage::class.java) }

    private fun stubCreate() {
        every { anyAddSettlement() } returns settlement()
        every { tabEntryService.getTabEntry(entryId) } returns settlement()
    }

    private fun stubUpdate() {
        every { anyUpdateSettlement() } returns settlement()
        every { tabEntryService.getTabEntry(entryId) } returns settlement()
    }

    private fun MockKMatcherScope.anyAddSettlement() =
        tabEntryService.addSettlement(
            groupId = any(),
            creatorId = any(),
            paidByUserId = any(),
            receivedByUserId = any(),
            title = any(),
            description = any(),
            amount = any(),
            currency = any(),
            exchangeRate = any(),
            entryDate = any(),
            tabEntryId = any(),
        )

    private fun MockKMatcherScope.anyUpdateSettlement() =
        tabEntryService.updateSettlement(
            tabEntryId = any(),
            modifiedByUserId = any(),
            paidByUserId = any(),
            receivedByUserId = any(),
            title = any(),
            description = any(),
            amount = any(),
            currency = any(),
            exchangeRate = any(),
            entryDate = any(),
        )

    private fun session(
        userId: UUID,
        sessionId: String,
        capturedFrames: MutableList<TextMessage>,
    ): WebSocketSession {
        val frame = slot<TextMessage>()
        return mockk<WebSocketSession>(relaxed = true) {
            every { id } returns sessionId
            every { isOpen } returns true
            every { handshakeHeaders } returns
                HttpHeaders().apply { setBearerAuth(jwtService.generateAccessToken(userId)) }
            every { uri } returns URI("wss://localhost/ws/group")
            every { sendMessage(capture(frame)) } answers { capturedFrames.add(frame.captured) }
        }
    }

    private fun participant(id: UUID = userId) =
        GroupParticipant(
            userId = id,
            username = "u",
            email = null,
            userType = UserType.REGISTERED,
        )

    private fun group() =
        Group(
            id = groupId,
            title = "g",
            description = null,
            defaultCurrency = Currency.getInstance("EUR"),
            participants = setOf(participant()),
            creator = participant(),
            inviteToken = "tok",
            lastActivityAt = Instant.EPOCH,
            createdAt = Instant.EPOCH,
        )

    private fun newSettlementDto(id: UUID? = entryId) =
        NewTabEntryDto.Settlement(
            id = id,
            groupId = groupId,
            paidByUserId = userId,
            title = "Payback",
            description = "",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryDate = LocalDate.of(2026, 7, 31),
            receivedByUserId = receiverId,
        )

    private fun settlement(
        title: String = "Payback",
        deletedAt: Instant? = null,
    ) = TabEntry.Settlement(
        id = entryId,
        groupId = groupId,
        creator = participant(),
        paidBy = participant(),
        title = title,
        description = "",
        amount = BigDecimal("10.00"),
        currency = Currency.getInstance("EUR"),
        receivedBy = participant(receiverId),
        entryDate = LocalDate.of(2026, 7, 31),
        createdAt = Instant.EPOCH,
        lastModifiedAt = Instant.EPOCH,
        lastModifiedBy = participant(),
        version = 1,
        deletedAt = deletedAt,
        deletedBy = deletedAt?.let { participant() },
    )

    private companion object {
        /** Comfortably past the handler's 10-minute replay TTL. */
        private const val WELL_PAST_TTL_MS = 11 * 60 * 1000L

        /** A cap the tests are never trying to hit. */
        private const val MANY = 1_000

        /** Mirrors the handler's per-session window. */
        private const val MAX_MESSAGES_PER_WINDOW = 30
    }
}
