package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.groups.api.dto.ActivityChangeFieldDto
import de.tabmates.server.groups.domain.exception.InvalidActivityRequestException
import de.tabmates.server.groups.infra.database.entities.GroupActivityChangeEntity
import de.tabmates.server.groups.infra.database.entities.GroupActivityEntity
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.repositories.GroupActivityChangeRepository
import de.tabmates.server.groups.infra.database.repositories.GroupActivityRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Pageable
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The read side of the activity log. Unlike /api/sync, this feed is a history: the client advances
 * a cursor past what it has seen and never asks for it again, so an off-by-one on the `since`
 * boundary or a leaked cross-group row is unrecoverable on the client rather than self-healing.
 */
class GroupActivityFeedTest {
    private val groupActivityRepository = mockk<GroupActivityRepository>(relaxed = true)
    private val groupActivityChangeRepository = mockk<GroupActivityChangeRepository>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val entityManager = mockk<EntityManager>(relaxed = true)

    private val service =
        GroupActivityService(
            groupActivityRepository = groupActivityRepository,
            groupActivityChangeRepository = groupActivityChangeRepository,
            applicationEventPublisher = applicationEventPublisher,
            entityManager = entityManager,
        )

    private val userId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()

    private fun activity(seq: Long) =
        GroupActivityEntity(
            id = UUID.randomUUID(),
            seq = seq,
            groupId = groupId,
            occurredAt = Instant.now(),
            actorUserId = userId,
            type = ActivityType.ENTRY_CREATED,
        )

    private fun feedReturns(vararg rows: GroupActivityEntity) {
        every { groupActivityRepository.findFeedPage(any(), any(), any()) } returns rows.toList()
    }

    @Test
    fun `a full page reports more to come and a cursor to resume from`() {
        // limit + 1 rows come back, so the extra one is the "there is another page" signal.
        feedReturns(activity(1), activity(2), activity(3))

        val result = service.feed(userId, since = null, limit = 2)

        assertEquals(listOf(1L, 2L), result.events.map { it.seq })
        assertTrue(result.hasMore)
        assertEquals(2L, result.nextCursor)
    }

    @Test
    fun `a partial page ends the loop`() {
        feedReturns(activity(1), activity(2))

        val result = service.feed(userId, since = null, limit = 5)

        assertEquals(2, result.events.size)
        assertFalse(result.hasMore)
        assertEquals(2L, result.nextCursor)
    }

    @Test
    fun `an empty page has no cursor to advance to`() {
        feedReturns()

        val result = service.feed(userId, since = 99, limit = null)

        assertTrue(result.events.isEmpty())
        assertNull(result.nextCursor)
        assertFalse(result.hasMore)
    }

    @Test
    fun `since is passed through as an exclusive lower bound`() {
        // The query is `seq > since`, so handing back the client's own cursor would replay an event
        // it already has. Assert the value reaches the repository untouched.
        val sinceSlot = slot<Long>()
        every {
            groupActivityRepository.findFeedPage(any(), capture(sinceSlot), any())
        } returns emptyList()

        service.feed(userId, since = 42, limit = null)

        assertEquals(42L, sinceSlot.captured)
    }

    @Test
    fun `no since starts below the first seq`() {
        val sinceSlot = slot<Long>()
        every {
            groupActivityRepository.findFeedPage(any(), capture(sinceSlot), any())
        } returns emptyList()

        service.feed(userId, since = null, limit = null)

        // seq is a BIGSERIAL starting at 1, so 0 is "everything".
        assertEquals(0L, sinceSlot.captured)
    }

    @Test
    fun `the feed is scoped to the requesting user`() {
        // Group scoping lives in the query's membership subquery; what the service must guarantee
        // is that it is the caller's id being scoped by, never one taken from the request body.
        feedReturns()

        service.feed(userId, since = null, limit = null)

        verify(exactly = 1) { groupActivityRepository.findFeedPage(userId, any(), any()) }
    }

    @Test
    fun `limit defaults to 200 and is clamped at 500`() {
        val pageable = slot<Pageable>()
        every {
            groupActivityRepository.findFeedPage(any(), any(), capture(pageable))
        } returns emptyList()

        service.feed(userId, since = null, limit = null)
        assertEquals(201, pageable.captured.pageSize)

        service.feed(userId, since = null, limit = 10_000)
        assertEquals(501, pageable.captured.pageSize)
    }

    @Test
    fun `a non-positive limit is rejected`() {
        assertThrows<InvalidActivityRequestException> { service.feed(userId, since = null, limit = 0) }
        assertThrows<InvalidActivityRequestException> { service.feed(userId, since = null, limit = -1) }
    }

    @Test
    fun `changes are loaded for the page in one query and attached to their own event`() {
        val first = activity(1)
        val second = activity(2)
        feedReturns(first, second)
        every { groupActivityChangeRepository.findByActivityIdIn(any()) } returns
            listOf(change(first.id!!, ActivityChangeField.TITLE, "a", "b"))

        val result = service.feed(userId, since = null, limit = 10)

        assertEquals(1, result.events[0].changes.size)
        assertEquals(
            ActivityChangeFieldDto.TITLE,
            result.events[0]
                .changes
                .single()
                .field,
        )
        assertEquals(
            "b",
            result.events[0]
                .changes
                .single()
                .newValue,
        )
        assertTrue(result.events[1].changes.isEmpty())
        // One query for the whole page, not one per event.
        verify(exactly = 1) { groupActivityChangeRepository.findByActivityIdIn(any()) }
    }

    @Test
    fun `an empty page skips the change query entirely`() {
        feedReturns()

        service.feed(userId, since = null, limit = 10)

        verify(exactly = 0) { groupActivityChangeRepository.findByActivityIdIn(any()) }
    }

    private fun change(
        activityId: GroupActivityId,
        field: ActivityChangeField,
        old: String?,
        new: String?,
    ) = GroupActivityChangeEntity(
        id = UUID.randomUUID(),
        activityId = activityId,
        field = field,
        oldValue = old,
        newValue = new,
    )
}
