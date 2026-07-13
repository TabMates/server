package de.tabmates.server.common.infra.messagequeue

import de.tabmates.server.common.domain.events.TabMatesEvent
import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.events.user.UserEvent
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageProperties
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
    fun `TabGroupEvent NewEntry round-trips and preserves its UserId set`() {
        val event =
            TabGroupEvent.NewEntry(
                creatorId = UUID.randomUUID(),
                creatorUsername = "alice",
                userIdsInGroup = setOf(UUID.randomUUID(), UUID.randomUUID()),
                groupId = UUID.randomUUID(),
            )

        val result = roundTrip(event)

        assertEquals(event, result)
        assertEquals(event.userIdsInGroup, (result as TabGroupEvent.NewEntry).userIdsInGroup)
    }

    @Test
    fun `NewEntry with an empty UserId set round-trips`() {
        val event =
            TabGroupEvent.NewEntry(
                creatorId = UUID.randomUUID(),
                creatorUsername = "alice",
                userIdsInGroup = emptySet(),
                groupId = UUID.randomUUID(),
            )

        val result = roundTrip(event)

        assertEquals(event, result)
        assertTrue((result as TabGroupEvent.NewEntry).userIdsInGroup.isEmpty())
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
