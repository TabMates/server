package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.infra.database.entities.GroupEntity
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
import io.mockk.slot
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The cross-module TabGroupEvents published here drive push notifications in the notification
 * module. These tests lock in the field mapping (entry kind, names, amounts, recipients) so a
 * refactor can't silently break notification content.
 */
class TabGroupEventPublishingTest {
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
    private val recorderId = UUID.randomUUID()
    private val payerId = UUID.randomUUID()
    private val receiverId = UUID.randomUUID()

    private fun participant(
        userId: UUID,
        username: String,
    ) = GroupParticipantEntity(
        userId = userId,
        username = username,
        email = "$userId@x.test",
        userType = UserTypeDatabase.REGISTERED,
    )

    private val recorder = participant(recorderId, "recorder")
    private val payer = participant(payerId, "payer")
    private val receiver = participant(receiverId, "receiver")

    private fun group(): GroupEntity =
        GroupEntity(
            id = groupId,
            title = "Rome Trip",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = recorder,
            participants = setOf(recorder, payer, receiver),
            inviteToken = "tok",
        )

    private fun settlementEntity() =
        TabEntryEntity(
            id = entryId,
            title = "Settlement",
            description = "",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.SETTLEMENT,
            entryDate = LocalDate.now(),
            groupId = groupId,
            creatorId = recorderId,
            creator = recorder,
            paidByUserId = payerId,
            paidBy = payer,
            receivedByUserId = receiverId,
            receivedBy = receiver,
            lastModifiedByUserId = recorderId,
            lastModifiedBy = recorder,
        )

    private fun expenseEntity() =
        TabEntryEntity(
            id = entryId,
            title = "Pizza",
            description = "",
            amount = BigDecimal("24.50"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.EXPENSE,
            entryDate = LocalDate.now(),
            groupId = groupId,
            creatorId = recorderId,
            creator = recorder,
            paidByUserId = payerId,
            paidBy = payer,
            receivedByUserId = null,
            receivedBy = null,
            lastModifiedByUserId = recorderId,
            lastModifiedBy = recorder,
        )

    @Test
    fun `adding a settlement publishes EntryAdded with payer and payee`() {
        every { groupRepository.findGroupById(groupId, recorderId) } returns group()
        every { groupParticipantRepository.findById(recorderId) } returns Optional.of(recorder)
        every { groupParticipantRepository.findById(payerId) } returns Optional.of(payer)
        every { groupParticipantRepository.findById(receiverId) } returns Optional.of(receiver)
        every { tabEntryRepository.findById(entryId) } returns
            Optional.empty() andThen Optional.of(settlementEntity())
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
        val published = slot<TabGroupEvent>()
        every { eventPublisher.publish(capture(published)) } returns true

        service.addSettlement(
            groupId = groupId,
            creatorId = recorderId,
            paidByUserId = payerId,
            receivedByUserId = receiverId,
            title = "Settlement",
            description = "",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryDate = LocalDate.now(),
            tabEntryId = entryId,
        )

        val event = assertIs<TabGroupEvent.EntryAdded>(published.captured)
        assertEquals(TabGroupEvent.EntryKind.SETTLEMENT, event.entryKind)
        assertEquals("Rome Trip", event.groupName)
        assertEquals("recorder", event.actorUsername)
        assertEquals("payer", event.payerUsername)
        assertEquals("receiver", event.payeeUsername)
        assertEquals(BigDecimal("10.00"), event.amount)
        assertEquals("EUR", event.currencyCode)
        assertEquals(setOf(recorderId, payerId, receiverId), event.recipientUserIds)
    }

    @Test
    fun `deleting an expense publishes EntryDeleted without settlement names`() {
        val entity = expenseEntity()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entity)
        every { groupRepository.findGroupById(groupId, recorderId) } returns group()
        every { groupParticipantRepository.findById(recorderId) } returns Optional.of(recorder)
        every { tabEntryRepository.save(any()) } answers { firstArg() }
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
        val published = slot<TabGroupEvent>()
        every { eventPublisher.publish(capture(published)) } returns true

        service.deleteTabEntry(tabEntryId = entryId, deletedByUserId = recorderId)

        val event = assertIs<TabGroupEvent.EntryDeleted>(published.captured)
        assertEquals(TabGroupEvent.EntryKind.EXPENSE, event.entryKind)
        assertEquals("Pizza", event.entryTitle)
        assertEquals("recorder", event.actorUsername)
        assertNull(event.payerUsername)
        assertNull(event.payeeUsername)
        assertEquals(setOf(recorderId, payerId, receiverId), event.recipientUserIds)
    }
}
