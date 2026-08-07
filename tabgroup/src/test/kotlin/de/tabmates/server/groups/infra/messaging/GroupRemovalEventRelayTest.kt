package de.tabmates.server.groups.infra.messaging

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.GroupParticipantRemovedEvent
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals

/**
 * The relay exists to move the broker publish out of the removing transaction. What it must get
 * right is the split: two events, two audiences, because the copy differs by who is reading.
 */
class GroupRemovalEventRelayTest {
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val relay = GroupRemovalEventRelay(eventPublisher)

    private val groupId = UUID.randomUUID()
    private val actorId = UUID.randomUUID()
    private val removedUserId = UUID.randomUUID()
    private val bystanderId = UUID.randomUUID()

    @Test
    fun `a committed removal is announced to the remaining members and to the removed user`() {
        val published = mutableListOf<TabGroupEvent>()
        every { eventPublisher.publish(capture(published)) } returns true

        relay.onParticipantRemoved(
            GroupParticipantRemovedEvent(
                groupId = groupId,
                groupName = "Rome Trip",
                actorId = actorId,
                actorUsername = "Anna",
                removedUserId = removedUserId,
                removedUsername = "Carol",
                remainingParticipantIds = setOf(actorId, bystanderId),
            ),
        )

        val toOthers = published.filterIsInstance<TabGroupEvent.ParticipantRemoved>().single()
        assertEquals(setOf(actorId, bystanderId), toOthers.recipientUserIds)
        assertEquals("Rome Trip", toOthers.groupName)
        assertEquals(removedUserId, toOthers.removedUserId)
        assertEquals("Carol", toOthers.removedUsername)

        // Alone, because its content addresses the reader as "you".
        val toRemovedUser = published.filterIsInstance<TabGroupEvent.RemovedFromGroup>().single()
        assertEquals(setOf(removedUserId), toRemovedUser.recipientUserIds)
        assertEquals(actorId, toRemovedUser.actorId)
        assertEquals("Anna", toRemovedUser.actorUsername)
    }
}
