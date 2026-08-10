package de.tabmates.server.groups.service

import de.tabmates.server.groups.api.dto.TabEntryDto
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Covers the account-wide sync endpoint routing: no cursor -> full snapshot queries; a cursor ->
 * delta queries. Both paths must always return the full set of active group ids for client pruning.
 */
class SyncServiceTest {
    private val groupRepository = mockk<GroupRepository>(relaxed = true)
    private val tabEntryRepository = mockk<TabEntryRepository>(relaxed = true)

    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)
    private val recurringRuleRepository = mockk<RecurringRuleRepository>(relaxed = true)

    private val service =
        SyncService(
            groupRepository = groupRepository,
            tabEntryRepository = tabEntryRepository,
            recurringSeriesRepository = recurringSeriesRepository,
            recurringRuleRepository = recurringRuleRepository,
        )

    private val userId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val entryId = UUID.randomUUID()

    private val creator =
        GroupParticipantEntity(
            userId = userId,
            username = "creator",
            email = "c@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private fun group() =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = creator,
            participants = setOf(creator),
            inviteToken = "tok",
        )

    private fun entry() =
        TabEntryEntity(
            id = entryId,
            title = "e",
            description = "d",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.EXPENSE,
            entryDate = LocalDate.now(),
            groupId = groupId,
            creatorId = userId,
            creator = creator,
            paidByUserId = userId,
            paidBy = creator,
            lastModifiedByUserId = userId,
            lastModifiedBy = creator,
        )

    @Test
    fun `no cursor returns full snapshot via snapshot queries`() {
        every { groupRepository.findAllByUserId(userId) } returns listOf(group())
        every { groupRepository.findAllGroupIdsByUserId(userId) } returns listOf(groupId)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(setOf(groupId)) } returns listOf(entry())
        every { tabEntryRepository.findAllByUserGroups(userId) } returns listOf(entry())

        val result = service.sync(userId, since = null)

        assertEquals(1, result.groups.size)
        assertEquals(1, result.tabEntries.size)
        assertEquals(listOf(groupId), result.activeGroupIds)
        verify(exactly = 1) { tabEntryRepository.findAllByUserGroups(userId) }
        verify(exactly = 0) { tabEntryRepository.findByUserGroupsModifiedAfter(any(), any()) }
        verify(exactly = 0) { groupRepository.findAllByUserIdUpdatedAfter(any(), any()) }
    }

    @Test
    fun `cursor returns delta via since-filtered queries`() {
        val since = Instant.now().minusSeconds(60)
        every { groupRepository.findAllByUserIdUpdatedAfter(userId, since) } returns listOf(group())
        every { groupRepository.findAllGroupIdsByUserId(userId) } returns listOf(groupId)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(setOf(groupId)) } returns listOf(entry())
        every { tabEntryRepository.findByUserGroupsModifiedAfter(userId, since) } returns listOf(entry())

        val result = service.sync(userId, since = since)

        assertEquals(1, result.groups.size)
        assertEquals(1, result.tabEntries.size)
        assertTrue(result.serverTime >= since)
        verify(exactly = 1) { tabEntryRepository.findByUserGroupsModifiedAfter(userId, since) }
        verify(exactly = 0) { tabEntryRepository.findAllByUserGroups(any()) }
        verify(exactly = 0) { groupRepository.findAllByUserId(any()) }
    }

    @Test
    fun `exchangeRate round-trips into the sync response DTO`() {
        val foreignEntry =
            entry().apply {
                currency = Currency.getInstance("USD")
                exchangeRate = BigDecimal("0.92345678")
            }
        every { groupRepository.findAllByUserId(userId) } returns listOf(group())
        every { groupRepository.findAllGroupIdsByUserId(userId) } returns listOf(groupId)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(setOf(groupId)) } returns listOf(foreignEntry)
        every { tabEntryRepository.findAllByUserGroups(userId) } returns listOf(foreignEntry)

        val result = service.sync(userId, since = null)

        val dto = result.tabEntries.single() as TabEntryDto.Expense
        assertEquals(0, BigDecimal("0.92345678").compareTo(dto.exchangeRate))
    }

    @Test
    fun `empty group set skips latest-entry lookup`() {
        every { groupRepository.findAllByUserId(userId) } returns emptyList()
        every { groupRepository.findAllGroupIdsByUserId(userId) } returns emptyList()
        every { tabEntryRepository.findAllByUserGroups(userId) } returns emptyList()

        val result = service.sync(userId, since = null)

        assertTrue(result.groups.isEmpty())
        assertTrue(result.activeGroupIds.isEmpty())
        verify(exactly = 0) { tabEntryRepository.findLatestTabEntryByGroupIds(any()) }
    }
}
