package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.model.Split
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals

/**
 * Offline-first replay safety: re-sending a create with an already-persisted client id must be a
 * no-op that returns the existing entry, never a duplicate insert or an error. See addSplitEntry.
 */
class TabEntryCreateIdempotencyTest {
    private val groupRepository = mockk<GroupRepository>(relaxed = true)
    private val groupParticipantRepository = mockk<GroupParticipantRepository>(relaxed = true)
    private val tabEntryRepository = mockk<TabEntryRepository>(relaxed = true)
    private val tabEntryHistoryRepository = mockk<TabEntryHistoryRepository>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val tabEntrySplitRepository = mockk<TabEntrySplitRepository>(relaxed = true)
    private val groupActivityService = mockk<GroupActivityService>(relaxed = true)

    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)

    private val service =
        TabEntryService(
            groupRepository = groupRepository,
            groupParticipantRepository = groupParticipantRepository,
            tabEntryRepository = tabEntryRepository,
            tabEntryHistoryRepository = tabEntryHistoryRepository,
            applicationEventPublisher = applicationEventPublisher,
            eventPublisher = eventPublisher,
            tabEntrySplitRepository = tabEntrySplitRepository,
            groupActivityService = groupActivityService,
            recurringSeriesRepository = recurringSeriesRepository,
        )

    private val groupId = UUID.randomUUID()
    private val entryId = UUID.randomUUID()
    private val creatorId = UUID.randomUUID()

    private val creator =
        GroupParticipantEntity(
            userId = creatorId,
            username = "creator",
            email = "c@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private val receiverId = UUID.randomUUID()
    private val receiver =
        GroupParticipantEntity(
            userId = receiverId,
            username = "receiver",
            email = "r@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private val existing =
        TabEntryEntity(
            id = entryId,
            title = "already there",
            description = "d",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.EXPENSE,
            entryDate = LocalDate.now(),
            groupId = groupId,
            creatorId = creatorId,
            creator = creator,
            paidByUserId = creatorId,
            paidBy = creator,
            lastModifiedByUserId = creatorId,
            lastModifiedBy = creator,
        )

    private val existingSettlement =
        TabEntryEntity(
            id = entryId,
            title = "settled",
            description = "d",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.SETTLEMENT,
            entryDate = LocalDate.now(),
            groupId = groupId,
            creatorId = creatorId,
            creator = creator,
            paidByUserId = creatorId,
            paidBy = creator,
            receivedByUserId = receiverId,
            receivedBy = receiver,
            lastModifiedByUserId = creatorId,
            lastModifiedBy = creator,
        )

    @Test
    fun `re-sent create with existing id returns existing entry without inserting`() {
        every { tabEntryRepository.findById(entryId) } returns Optional.of(existing)

        val result =
            service.addExpense(
                groupId = groupId,
                creatorId = creatorId,
                paidByUserId = creatorId,
                title = "already there",
                description = "d",
                amount = BigDecimal("10.00"),
                currency = Currency.getInstance("EUR"),
                entryDate = LocalDate.now(),
                splits =
                    listOf(
                        TabEntrySplit(
                            id = UUID.randomUUID(),
                            participantId = creatorId,
                            participant = null,
                            split = Split.Equal,
                            resolvedAmount = BigDecimal("10.00"),
                        ),
                    ),
                tabEntryId = entryId,
            )

        assertEquals(entryId, result.id)
        verify(exactly = 0) {
            tabEntryRepository.insertWithId(
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        }
    }

    @Test
    fun `re-sent settlement with existing id returns existing entry without inserting`() {
        every { tabEntryRepository.findById(entryId) } returns Optional.of(existingSettlement)

        val result =
            service.addSettlement(
                groupId = groupId,
                creatorId = creatorId,
                paidByUserId = creatorId,
                receivedByUserId = receiverId,
                title = "settled",
                description = "d",
                amount = BigDecimal("10.00"),
                currency = Currency.getInstance("EUR"),
                entryDate = LocalDate.now(),
                tabEntryId = entryId,
            )

        assertEquals(entryId, result.id)
        verify(exactly = 0) {
            tabEntryRepository.insertWithId(
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        }
    }

    /**
     * The replay lookup runs before any authorization, on an id the caller chose. Unscoped, it hands
     * back the title, amount and participants of any entry on the server to whoever names its id.
     * A mismatch has to fall through into the normal path rather than answer from another group.
     *
     * Checked on both entry paths, because addSplitEntry and addSettlement carry their own copy of
     * the lookup — the scoping holding on one says nothing about the other.
     */
    @Test
    fun `a replay id belonging to another group is not answered from, on the split path`() {
        val otherGroupId = UUID.randomUUID()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(existing)
        every { groupRepository.findGroupById(otherGroupId, creatorId) } returns null

        assertThrows<GroupNotFoundException> {
            service.addExpense(
                groupId = otherGroupId,
                creatorId = creatorId,
                paidByUserId = creatorId,
                title = "probe",
                description = "d",
                amount = BigDecimal("10.00"),
                currency = Currency.getInstance("EUR"),
                entryDate = LocalDate.now(),
                splits =
                    listOf(
                        TabEntrySplit(
                            id = UUID.randomUUID(),
                            participantId = creatorId,
                            participant = null,
                            split = Split.Equal,
                            resolvedAmount = BigDecimal("10.00"),
                        ),
                    ),
                tabEntryId = entryId,
            )
        }
    }

    @Test
    fun `a replay id belonging to another group is not answered from`() {
        val otherGroupId = UUID.randomUUID()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(existing)
        every { groupRepository.findGroupById(otherGroupId, creatorId) } returns null

        assertThrows<GroupNotFoundException> {
            service.addSettlement(
                groupId = otherGroupId,
                creatorId = creatorId,
                paidByUserId = creatorId,
                receivedByUserId = receiverId,
                title = "probe",
                description = "d",
                amount = BigDecimal("10.00"),
                currency = Currency.getInstance("EUR"),
                entryDate = LocalDate.now(),
                tabEntryId = entryId,
            )
        }
    }
}
