package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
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
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Regression coverage for the tab-entry update path. Updates flow in over the WebSocket
 * (`UPDATED_TAB_ENTRY`); when the service rejects an update it must throw so the handler can
 * report it to the client instead of the edit silently reverting on the next sync.
 */
class TabEntryUpdateServiceTest {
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
    private val paidById = UUID.randomUUID()

    private fun participant(
        userId: UUID,
        username: String = "u-$userId",
    ) = GroupParticipantEntity(
        userId = userId,
        username = username,
        email = "$userId@x.test",
        userType = UserTypeDatabase.REGISTERED,
    )

    private val creator = participant(creatorId, "creator")
    private val paidBy = participant(paidById, "paidBy")

    private fun group(): GroupEntity =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = creator,
            participants = setOf(creator, paidBy),
            inviteToken = "tok",
        )

    private fun expenseEntity(
        entryType: EntryTypeDatabase = EntryTypeDatabase.EXPENSE,
        deletedAt: Instant? = null,
    ) = TabEntryEntity(
        id = entryId,
        title = "old title",
        description = "old desc",
        amount = BigDecimal("10.00"),
        currency = Currency.getInstance("EUR"),
        entryType = entryType,
        entryDate = LocalDate.now(),
        groupId = groupId,
        creatorId = creatorId,
        creator = creator,
        paidByUserId = paidById,
        paidBy = paidBy,
        lastModifiedByUserId = creatorId,
        lastModifiedBy = creator,
        deletedAt = deletedAt,
    )

    @Test
    fun `update persists new fields and records history`() {
        val entry = expenseEntity()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupParticipantRepository.findById(creatorId) } returns Optional.of(creator)
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { tabEntryRepository.save(any()) } answers { firstArg() }
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "new title",
            amount = BigDecimal("25.00"),
        )

        assertEquals("new title", entry.title)
        assertEquals(0, BigDecimal("25.00").compareTo(entry.amount))
        verify(exactly = 1) { tabEntryRepository.save(entry) }
        verify(exactly = 1) { tabEntryHistoryRepository.save(any()) }
    }

    @Test
    fun `update writes exchangeRate as full replacement`() {
        val entry = expenseEntity().apply { exchangeRate = BigDecimal("1.08000000") }
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupParticipantRepository.findById(creatorId) } returns Optional.of(creator)
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { tabEntryRepository.save(any()) } answers { firstArg() }
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            exchangeRate = BigDecimal("0.92"),
        )

        assertEquals(0, BigDecimal("0.92").compareTo(entry.exchangeRate))
    }

    @Test
    fun `update without exchangeRate clears a previously locked rate`() {
        // Null is meaningful (entry moved back to the group's own currency), so the update path
        // must not treat it as "keep the old value" like the other nullable parameters.
        val entry = expenseEntity().apply { exchangeRate = BigDecimal("1.08000000") }
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupParticipantRepository.findById(creatorId) } returns Optional.of(creator)
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { tabEntryRepository.save(any()) } answers { firstArg() }
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "still the same expense",
        )

        assertNull(entry.exchangeRate)
    }

    @Test
    fun `update of a missing entry throws TabEntryNotFound`() {
        every { tabEntryRepository.findById(entryId) } returns Optional.empty()

        assertThrows<TabEntryNotFoundException> {
            service.updateExpense(tabEntryId = entryId, modifiedByUserId = creatorId, title = "x")
        }
        verify(exactly = 0) { tabEntryRepository.save(any()) }
    }

    @Test
    fun `update of a soft-deleted entry throws TabEntryNotFound`() {
        every { tabEntryRepository.findById(entryId) } returns
            Optional.of(expenseEntity(deletedAt = Instant.now()))

        assertThrows<TabEntryNotFoundException> {
            service.updateExpense(tabEntryId = entryId, modifiedByUserId = creatorId, title = "x")
        }
        verify(exactly = 0) { tabEntryRepository.save(any()) }
    }

    @Test
    fun `updating a settlement as an expense throws InvalidTabEntry`() {
        every {
            tabEntryRepository.findById(entryId)
        } returns Optional.of(expenseEntity(entryType = EntryTypeDatabase.SETTLEMENT))

        assertThrows<InvalidTabEntryException> {
            service.updateExpense(tabEntryId = entryId, modifiedByUserId = creatorId, title = "x")
        }
        verify(exactly = 0) { tabEntryRepository.save(any()) }
    }
}
