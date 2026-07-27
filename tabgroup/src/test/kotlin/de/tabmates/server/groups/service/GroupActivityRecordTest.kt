package de.tabmates.server.groups.service

import de.tabmates.server.groups.api.dto.ActivityChangeFieldDto
import de.tabmates.server.groups.api.dto.ActivityTypeDto
import de.tabmates.server.groups.api.dto.EntryTypeDto
import de.tabmates.server.groups.domain.event.ActivityRecordedEvent
import de.tabmates.server.groups.infra.database.entities.GroupActivityChangeEntity
import de.tabmates.server.groups.infra.database.entities.GroupActivityEntity
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupActivityChangeRepository
import de.tabmates.server.groups.infra.database.repositories.GroupActivityRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The write path. Two things matter beyond persisting the row: the sequence lock has to be taken
 * before the insert (afterwards it guarantees nothing), and the broadcast payload has to carry the
 * database-assigned seq, which only exists after a flush.
 */
class GroupActivityRecordTest {
    private val groupActivityRepository = mockk<GroupActivityRepository>()
    private val groupActivityChangeRepository = mockk<GroupActivityChangeRepository>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val lockQuery = mockk<Query>(relaxed = true)
    private val entityManager =
        mockk<EntityManager> {
            every { createNativeQuery(any<String>()) } returns lockQuery
        }

    private val service =
        GroupActivityService(
            groupActivityRepository = groupActivityRepository,
            groupActivityChangeRepository = groupActivityChangeRepository,
            applicationEventPublisher = applicationEventPublisher,
            entityManager = entityManager,
        )

    private val groupId = UUID.randomUUID()
    private val actorId = UUID.randomUUID()
    private val entryId = UUID.randomUUID()

    init {
        every { lockQuery.setParameter(any<String>(), any()) } returns lockQuery
        // Stand in for BIGSERIAL: the database assigns id and seq during the flush.
        every { groupActivityRepository.saveAndFlush(any()) } answers {
            (firstArg() as GroupActivityEntity).apply {
                id = UUID.randomUUID()
                seq = 7L
            }
        }
    }

    @Test
    fun `the sequence lock is taken before the row is inserted`() {
        service.record(
            groupId = groupId,
            actorUserId = actorId,
            type = ActivityType.GROUP_CREATED,
        )

        // Order is the whole point: taking the lock after the insert would leave seq order and
        // commit order free to disagree, which is what silently loses rows for a polling client.
        verifyOrder {
            entityManager.createNativeQuery(match<String> { it.contains("pg_advisory_xact_lock") })
            groupActivityRepository.saveAndFlush(any())
        }
    }

    @Test
    fun `the broadcast payload carries the generated seq`() {
        val published = slot<ActivityRecordedEvent>()
        every { applicationEventPublisher.publishEvent(capture(published)) } returns Unit

        service.record(
            groupId = groupId,
            actorUserId = actorId,
            type = ActivityType.ENTRY_CREATED,
            tabEntryId = entryId,
            entryType = EntryTypeDatabase.EXPENSE,
            entryTitle = "Pizza",
            amount = BigDecimal("12.00"),
            currency = "EUR",
            entryVersion = 1,
        )

        val event = published.captured
        assertEquals(groupId, event.groupId)
        assertEquals(7L, event.event.seq)
        assertEquals(ActivityTypeDto.ENTRY_CREATED, event.event.type)
        assertEquals(EntryTypeDto.EXPENSE, event.event.entryType)
        assertEquals("Pizza", event.event.entryTitle)
        assertEquals("EUR", event.event.currencyCode)
        assertEquals(0, BigDecimal("12.00").compareTo(event.event.amount))
    }

    @Test
    fun `changes are persisted against the new row and mirrored into the payload`() {
        val saved = slot<List<GroupActivityChangeEntity>>()
        every { groupActivityChangeRepository.saveAll(capture(saved)) } answers { firstArg() }
        val published = slot<ActivityRecordedEvent>()
        every { applicationEventPublisher.publishEvent(capture(published)) } returns Unit
        val activity = slot<GroupActivityEntity>()
        every { groupActivityRepository.saveAndFlush(capture(activity)) } answers {
            (firstArg() as GroupActivityEntity).apply {
                id = UUID.randomUUID()
                seq = 7L
            }
        }

        service.record(
            groupId = groupId,
            actorUserId = actorId,
            type = ActivityType.ENTRY_UPDATED,
            tabEntryId = entryId,
            changes =
                listOf(
                    GroupActivityService.ActivityChange(ActivityChangeField.TITLE, "a", "b"),
                    GroupActivityService.ActivityChange(ActivityChangeField.SPLITS),
                ),
        )

        assertEquals(2, saved.captured.size)
        // Every change row hangs off the row that was just inserted, not off a stale id.
        assertTrue(saved.captured.all { it.activityId == activity.captured.id })
        assertEquals(
            listOf(ActivityChangeFieldDto.TITLE, ActivityChangeFieldDto.SPLITS),
            published.captured.event.changes
                .map { it.field },
        )
        // SPLITS is a flag, never a diff.
        val splits =
            published.captured.event.changes
                .single { it.field == ActivityChangeFieldDto.SPLITS }
        assertEquals(null, splits.oldValue)
        assertEquals(null, splits.newValue)
    }

    @Test
    fun `an event with no diff still publishes exactly one broadcast`() {
        service.record(
            groupId = groupId,
            actorUserId = actorId,
            type = ActivityType.MEMBER_LEFT,
            targetUserId = actorId,
            targetUsername = "ann",
        )

        verify(exactly = 1) { applicationEventPublisher.publishEvent(ofType(ActivityRecordedEvent::class)) }
    }
}
