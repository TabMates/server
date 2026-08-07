package de.tabmates.server.groups.api.websocket

import de.tabmates.server.common.service.JwtService
import de.tabmates.server.groups.api.dto.ActivityEventDto
import de.tabmates.server.groups.api.dto.ActivityTypeDto
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessage
import de.tabmates.server.groups.api.dto.ws.OutgoingWebSocketMessageType
import de.tabmates.server.groups.domain.event.ActivityRecordedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantLeftEvent
import de.tabmates.server.groups.domain.model.Group
import de.tabmates.server.groups.domain.model.GroupParticipant
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.service.GroupService
import de.tabmates.server.groups.service.TabEntryService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.time.Instant
import java.util.Currency
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
        sessionId: String = "session-1",
    ): WebSocketSession =
        mockk<WebSocketSession>(relaxed = true) {
            every { id } returns sessionId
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

    @Test
    fun `a recorded activity is broadcast to the group as ACTIVITY_EVENT with its seq`() {
        val groupId = UUID.randomUUID()
        val userId = UUID.randomUUID()
        val objectMapper = mockk<ObjectMapper>(relaxed = true)
        val activityHandler =
            TabGroupWebSocketHandler(
                tabEntryService = mockk<TabEntryService>(relaxed = true),
                objectMapper = objectMapper,
                groupService =
                    mockk<GroupService>(relaxed = true) {
                        every { findGroupsByUser(userId) } returns listOf(group(groupId, userId))
                    },
                jwtService = jwtService,
            )
        val session =
            session(headers = HttpHeaders().apply { setBearerAuth(jwtService.generateAccessToken(userId)) })
        every { session.isOpen } returns true
        activityHandler.afterConnectionEstablished(session)

        val event =
            ActivityEventDto(
                id = UUID.randomUUID(),
                seq = 42L,
                groupId = groupId,
                occurredAt = Instant.now(),
                actorUserId = userId,
                type = ActivityTypeDto.ENTRY_CREATED,
            )
        activityHandler.onActivityRecorded(ActivityRecordedEvent(groupId = groupId, event = event))

        // The payload is the ActivityEventDto itself, seq included — the client keys its cursor off
        // it, so a broadcast without seq would be unusable.
        verify { objectMapper.writeValueAsString(event) }
        verify {
            objectMapper.writeValueAsString(
                match<OutgoingWebSocketMessage> { it.type == OutgoingWebSocketMessageType.ACTIVITY_EVENT },
            )
        }
        verify { session.sendMessage(any()) }
    }

    /**
     * A removal is the one membership change the affected party cannot learn from the group
     * broadcast — they are no longer routed to that group. These two tests pin the resulting
     * asymmetry: the removed user gets a frame nobody else does, and gets it only when the
     * departure was not their own doing.
     */
    @Test
    fun `being removed sends the removed user a frame the rest of the group does not get`() {
        val groupId = UUID.randomUUID()
        val removedId = UUID.randomUUID()
        val removerId = UUID.randomUUID()
        val fixture = twoMemberGroup(groupId, removedId, removerId)

        fixture.handler.onLeftGroup(
            GroupParticipantLeftEvent(groupId = groupId, userId = removedId, removedByUserId = removerId),
        )

        assertEquals(listOf(OutgoingWebSocketMessageType.REMOVED_FROM_GROUP), fixture.framesTo(removedId))
        assertTrue(
            fixture.payloadsTo(removedId).single().contains(groupId.toString()),
            "the frame must name the group the client should drop",
        )
        assertEquals(listOf(OutgoingWebSocketMessageType.GROUP_METADATA_CHANGED), fixture.framesTo(removerId))
    }

    @Test
    fun `leaving on your own sends no removal frame`() {
        val groupId = UUID.randomUUID()
        val leaverId = UUID.randomUUID()
        val stayerId = UUID.randomUUID()
        val fixture = twoMemberGroup(groupId, leaverId, stayerId)

        fixture.handler.onLeftGroup(GroupParticipantLeftEvent(groupId = groupId, userId = leaverId))

        assertEquals(emptyList(), fixture.framesTo(leaverId), "they left, they already know")
        assertEquals(listOf(OutgoingWebSocketMessageType.GROUP_METADATA_CHANGED), fixture.framesTo(stayerId))
    }

    private class GroupFixture(
        val handler: TabGroupWebSocketHandler,
        private val sent: Map<UUID, MutableList<String>>,
        private val objectMapper: ObjectMapper,
    ) {
        fun payloadsTo(userId: UUID): List<String> = sent.getValue(userId)

        fun framesTo(userId: UUID): List<OutgoingWebSocketMessageType> =
            payloadsTo(userId).map {
                OutgoingWebSocketMessageType.valueOf(objectMapper.readTree(it).get("type").stringValue())
            }
    }

    /** Two members of one group, each on an open session whose outbound frames are captured. */
    private fun twoMemberGroup(
        groupId: UUID,
        vararg userIds: UUID,
    ): GroupFixture {
        val objectMapper = ObjectMapper()
        val groupService =
            mockk<GroupService>(relaxed = true) {
                userIds.forEach { userId ->
                    every { findGroupsByUser(userId) } returns listOf(group(groupId, userId))
                }
            }
        val handler =
            TabGroupWebSocketHandler(
                tabEntryService = mockk<TabEntryService>(relaxed = true),
                objectMapper = objectMapper,
                groupService = groupService,
                jwtService = jwtService,
            )

        val sent = userIds.associateWith { mutableListOf<String>() }
        userIds.forEachIndexed { index, userId ->
            val session =
                session(
                    headers = HttpHeaders().apply { setBearerAuth(jwtService.generateAccessToken(userId)) },
                    sessionId = "session-$index",
                )
            every { session.isOpen } returns true
            every { session.sendMessage(any()) } answers {
                sent.getValue(userId).add((firstArg<WebSocketMessage<*>>().payload as CharSequence).toString())
            }
            handler.afterConnectionEstablished(session)
        }

        return GroupFixture(handler, sent, objectMapper)
    }

    private fun group(
        groupId: UUID,
        userId: UUID,
    ): Group {
        val participant =
            GroupParticipant(
                userId = userId,
                username = "u",
                email = null,
                userType = UserType.REGISTERED,
            )
        return Group(
            id = groupId,
            title = "g",
            description = null,
            defaultCurrency = Currency.getInstance("EUR"),
            participants = setOf(participant),
            creator = participant,
            inviteToken = "tok",
            lastActivityAt = Instant.EPOCH,
            createdAt = Instant.EPOCH,
        )
    }
}
