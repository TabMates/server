package de.tabmates.server.user.service.deletion

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.infra.database.repositories.PendingUserDeletionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.util.UUID

class UserDeletionCascadePublisherTest {
    private val eventPublisher = mockk<EventPublisher>()
    private val pendingUserDeletionRepository = mockk<PendingUserDeletionRepository>(relaxed = true)

    private val publisher =
        UserDeletionCascadePublisher(
            eventPublisher = eventPublisher,
            pendingUserDeletionRepository = pendingUserDeletionRepository,
        )

    private val userId = UUID.randomUUID()

    @Test
    fun `clears the marker once the event has been sent`() {
        every { eventPublisher.publish(any<UserEvent.Deleted>()) } returns true

        publisher.publishAndClear(userId, "alice")

        verify(exactly = 1) { eventPublisher.publish(UserEvent.Deleted(userId, "alice")) }
        verify(exactly = 1) { pendingUserDeletionRepository.deleteById(userId) }
    }

    @Test
    fun `keeps the marker for the sweep when the send fails`() {
        every { eventPublisher.publish(any<UserEvent.Deleted>()) } returns false

        publisher.publishAndClear(userId, "alice")

        verify(exactly = 0) { pendingUserDeletionRepository.deleteById(any()) }
    }
}
