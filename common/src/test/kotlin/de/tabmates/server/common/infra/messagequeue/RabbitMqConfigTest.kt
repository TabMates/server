package de.tabmates.server.common.infra.messagequeue

import de.tabmates.server.common.domain.events.TabMatesEvent
import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.events.user.UserEvent
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageProperties
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RabbitMqConfigTest {
    private val converter = RabbitMqConfig().messageConverter()

    private fun roundTrip(event: TabMatesEvent): Any {
        val message = converter.toMessage(event, MessageProperties())
        return converter.fromMessage(message)
    }

    @Test
    fun `every UserEvent subtype round-trips to its concrete type`() {
        val userId: UUID = UUID.randomUUID()
        val events =
            listOf(
                UserEvent.Created(userId, "a@b.de", "alice", "tok"),
                UserEvent.Verified(userId, "a@b.de", "alice"),
                UserEvent.RequestResendVerification(userId, "a@b.de", "alice", "tok"),
                UserEvent.RequestResetPassword(userId, "a@b.de", "alice", "reset-tok", 30L),
                UserEvent.AnonymousUserCreated(userId, "bob"),
                UserEvent.UsernameUpdated(userId, "old", "new"),
                UserEvent.AnonymousToRegisteredMigrated(userId, "a@b.de", "alice", "tok"),
                UserEvent.RequestEmailChange(userId, "new@b.de", "alice", "tok"),
                UserEvent.EmailUpdated(userId, "a@b.de", "new@b.de", "alice"),
            )

        events.forEach { event ->
            val result = roundTrip(event)
            assertEquals(event::class, result::class, "type mismatch for $event")
            assertEquals(event, result)
        }
    }

    @Test
    fun `every TabGroupEvent subtype round-trips to its concrete type`() {
        val actorId: UUID = UUID.randomUUID()
        val groupId: UUID = UUID.randomUUID()
        val recipients = setOf(actorId, UUID.randomUUID())
        val removedUserId: UUID = UUID.randomUUID()
        val events =
            listOf(
                TabGroupEvent.EntryAdded(
                    tabEntryId = UUID.randomUUID(),
                    groupId = groupId,
                    groupName = "Rome Trip",
                    entryKind = TabGroupEvent.EntryKind.EXPENSE,
                    entryTitle = "Pizza",
                    amount = BigDecimal("24.50"),
                    currencyCode = "EUR",
                    actorId = actorId,
                    actorUsername = "alice",
                    recipientUserIds = recipients,
                ),
                TabGroupEvent.EntryUpdated(
                    tabEntryId = UUID.randomUUID(),
                    groupId = groupId,
                    groupName = "Rome Trip",
                    entryKind = TabGroupEvent.EntryKind.SETTLEMENT,
                    entryTitle = "Settlement",
                    amount = BigDecimal("100.00"),
                    currencyCode = "USD",
                    actorId = actorId,
                    actorUsername = "alice",
                    payerUsername = "alice",
                    payeeUsername = "bob",
                    recipientUserIds = recipients,
                ),
                TabGroupEvent.EntryDeleted(
                    tabEntryId = UUID.randomUUID(),
                    groupId = groupId,
                    groupName = "Rome Trip",
                    entryKind = TabGroupEvent.EntryKind.INCOME,
                    entryTitle = "Refund",
                    amount = BigDecimal("9.99"),
                    currencyCode = "EUR",
                    actorId = actorId,
                    actorUsername = "alice",
                    recipientUserIds = recipients,
                ),
                TabGroupEvent.ParticipantsJoined(
                    groupId = groupId,
                    groupName = "Rome Trip",
                    actorId = actorId,
                    actorUsername = "alice",
                    joinedUserIds = setOf(UUID.randomUUID()),
                    joinedUsernames = listOf("carol"),
                    recipientUserIds = recipients,
                ),
                TabGroupEvent.ParticipantRemoved(
                    groupId = groupId,
                    groupName = "Rome Trip",
                    actorId = actorId,
                    actorUsername = "alice",
                    removedUserId = removedUserId,
                    removedUsername = "carol",
                    // The removed user is deliberately absent — they get RemovedFromGroup instead.
                    recipientUserIds = recipients,
                ),
                TabGroupEvent.RemovedFromGroup(
                    groupId = groupId,
                    groupName = "Rome Trip",
                    actorId = actorId,
                    actorUsername = "alice",
                    removedUserId = removedUserId,
                    recipientUserIds = setOf(removedUserId),
                ),
            )

        events.forEach { event ->
            val result = roundTrip(event)
            assertEquals(event::class, result::class, "type mismatch for $event")
            assertEquals(event, result)
        }
    }

    /**
     * The removal events carry their audience as data, and their wording depends on it: one says
     * "you", the other names a third party. Nothing downstream re-checks who is being addressed, so
     * the audience is validated where it is set — including on the way in from the broker.
     */
    @Test
    fun `a removal event addressed to the wrong audience is rejected, not rendered`() {
        val groupId: UUID = UUID.randomUUID()
        val actorId: UUID = UUID.randomUUID()
        val removedUserId: UUID = UUID.randomUUID()
        val bystander: UUID = UUID.randomUUID()

        assertFailsWith<IllegalArgumentException> {
            TabGroupEvent.RemovedFromGroup(
                groupId = groupId,
                groupName = "Rome Trip",
                actorId = actorId,
                actorUsername = "alice",
                removedUserId = removedUserId,
                // Would tell a bystander "alice removed you from Rome Trip".
                recipientUserIds = setOf(removedUserId, bystander),
            )
        }

        assertFailsWith<IllegalArgumentException> {
            TabGroupEvent.ParticipantRemoved(
                groupId = groupId,
                groupName = "Rome Trip",
                actorId = actorId,
                actorUsername = "alice",
                removedUserId = removedUserId,
                removedUsername = "carol",
                // Would notify the removed user twice, once about themselves in the third person.
                recipientUserIds = setOf(bystander, removedUserId),
            )
        }
    }

    @Test
    fun `a malformed removal event from the broker never reaches a listener`() {
        val payload =
            """
            {
              "eventId": "${UUID.randomUUID()}",
              "exchange": "tabgroup.events",
              "occurredAt": "2026-08-06T09:00:00Z",
              "eventKey": "tabgroup.removed_from_group",
              "groupId": "${UUID.randomUUID()}",
              "groupName": "Rome Trip",
              "actorId": "${UUID.randomUUID()}",
              "actorUsername": "alice",
              "removedUserId": "${UUID.randomUUID()}",
              "recipientUserIds": ["${UUID.randomUUID()}"]
            }
            """.trimIndent()
        val message =
            Message(
                payload.toByteArray(),
                MessageProperties().apply {
                    contentType = MessageProperties.CONTENT_TYPE_JSON
                    setHeader("__TypeId__", TabGroupEvent.RemovedFromGroup::class.java.name)
                },
            )

        // Deserialization fails, so the listener container rejects the message rather than handing
        // a consumer an event whose copy would address the wrong person.
        assertFailsWith<Exception> { converter.fromMessage(message) }
    }

    @Test
    fun `EntryAdded preserves BigDecimal scale and nullable settlement fields`() {
        val event =
            TabGroupEvent.EntryAdded(
                tabEntryId = UUID.randomUUID(),
                groupId = UUID.randomUUID(),
                groupName = "Rome Trip",
                entryKind = TabGroupEvent.EntryKind.EXPENSE,
                entryTitle = "Pizza",
                amount = BigDecimal("24.50"),
                currencyCode = "EUR",
                actorId = UUID.randomUUID(),
                actorUsername = "alice",
                recipientUserIds = setOf(UUID.randomUUID()),
            )

        val result = roundTrip(event) as TabGroupEvent.EntryAdded

        assertEquals(BigDecimal("24.50"), result.amount)
        assertEquals(null, result.payerUsername)
        assertEquals(null, result.payeeUsername)
    }

    @Test
    fun `ParticipantsJoined with empty recipient set round-trips`() {
        val event =
            TabGroupEvent.ParticipantsJoined(
                groupId = UUID.randomUUID(),
                groupName = "Rome Trip",
                actorId = UUID.randomUUID(),
                actorUsername = "alice",
                joinedUserIds = setOf(UUID.randomUUID()),
                joinedUsernames = listOf("bob"),
                recipientUserIds = emptySet(),
            )

        val result = roundTrip(event)

        assertEquals(event, result)
        assertTrue((result as TabGroupEvent.ParticipantsJoined).recipientUserIds.isEmpty())
    }

    @Test
    fun `toMessage stamps the concrete class name into the __TypeId__ header`() {
        val event = UserEvent.AnonymousUserCreated(UUID.randomUUID(), "bob")

        val message = converter.toMessage(event, MessageProperties())

        assertEquals(
            UserEvent.AnonymousUserCreated::class.java.name,
            message.messageProperties.headers["__TypeId__"],
        )
    }

    @Test
    fun `a forged __TypeId__ pointing at an untrusted package is rejected`() {
        val forged =
            Message(
                "{}".toByteArray(),
                MessageProperties().apply {
                    contentType = MessageProperties.CONTENT_TYPE_JSON
                    setHeader("__TypeId__", "java.net.URL")
                },
            )

        val error = assertFailsWith<IllegalArgumentException> { converter.fromMessage(forged) }
        assertTrue(error.message!!.contains("trusted packages"))
    }
}
