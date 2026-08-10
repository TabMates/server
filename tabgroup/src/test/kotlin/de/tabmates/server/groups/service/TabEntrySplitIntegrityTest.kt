package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.model.Split
import de.tabmates.server.groups.domain.model.TabEntrySplit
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
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID

/**
 * Create-path integrity for EXPENSE/INCOME (H1/H2). Attributing payment or split shares to a
 * non-member, or sending amounts/splits that don't reconcile, must be rejected before anything is
 * persisted — these are the guard rails against balance manipulation.
 */
class TabEntrySplitIntegrityTest {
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
    private val memberId = UUID.randomUUID()
    private val outsiderId = UUID.randomUUID()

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
    private val member = participant(memberId, "member")

    private fun group(): GroupEntity =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = creator,
            participants = setOf(creator, member),
            inviteToken = "tok",
        )

    private fun insertedEntity() =
        TabEntryEntity(
            id = entryId,
            title = "Dinner",
            description = "",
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

    private fun split(
        participantId: UUID,
        resolvedAmount: String,
    ) = TabEntrySplit(
        id = UUID.randomUUID(),
        participantId = participantId,
        participant = null,
        split = Split.Equal,
        resolvedAmount = BigDecimal(resolvedAmount),
    )

    private fun mockHappyPath() {
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { groupParticipantRepository.findById(creatorId) } returns Optional.of(creator)
        // First lookup is the idempotency check (miss), second one loads the inserted row.
        every { tabEntryRepository.findById(entryId) } returns
            Optional.empty() andThen Optional.of(insertedEntity())
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
    }

    private fun addExpense(
        paidByUserId: UUID = creatorId,
        title: String = "Dinner",
        amount: BigDecimal = BigDecimal("10.00"),
        splits: List<TabEntrySplit> = listOf(split(creatorId, "10.00")),
    ) = service.addExpense(
        groupId = groupId,
        creatorId = creatorId,
        paidByUserId = paidByUserId,
        title = title,
        description = "",
        amount = amount,
        currency = Currency.getInstance("EUR"),
        entryDate = LocalDate.now(),
        splits = splits,
        tabEntryId = entryId,
    )

    @Test
    fun `a valid expense from a member is inserted`() {
        mockHappyPath()

        addExpense(splits = listOf(split(creatorId, "6.00"), split(memberId, "4.00")))

        verify(exactly = 1) {
            tabEntryRepository.insertWithId(
                id = entryId,
                title = "Dinner",
                description = "",
                amount = BigDecimal("10.00"),
                currency = "EUR",
                exchangeRate = null,
                entryType = EntryTypeDatabase.EXPENSE.name,
                entryDate = any(),
                groupId = groupId,
                creatorId = creatorId,
                paidByUserId = creatorId,
                receivedByUserId = null,
                lastModifiedByUserId = creatorId,
            )
        }
    }

    @Test
    fun `paidBy outside the group is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> { addExpense(paidByUserId = outsiderId) }
        verifyNoInsert()
    }

    @Test
    fun `a split participant outside the group is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> {
            addExpense(splits = listOf(split(outsiderId, "10.00")))
        }
        verifyNoInsert()
    }

    @Test
    fun `a non-positive amount is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> {
            addExpense(amount = BigDecimal.ZERO, splits = listOf(split(creatorId, "0.00")))
        }
        verifyNoInsert()
    }

    @Test
    fun `splits that do not sum to the amount are rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> {
            addExpense(amount = BigDecimal("10.00"), splits = listOf(split(creatorId, "5.00")))
        }
        verifyNoInsert()
    }

    @Test
    fun `a negative split amount is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> {
            addExpense(splits = listOf(split(creatorId, "-5.00"), split(memberId, "15.00")))
        }
        verifyNoInsert()
    }

    @Test
    fun `a duplicated split participant is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> {
            addExpense(splits = listOf(split(creatorId, "5.00"), split(creatorId, "5.00")))
        }
        verifyNoInsert()
    }

    @Test
    fun `an over-length title is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> { addExpense(title = "x".repeat(256)) }
        verifyNoInsert()
    }

    private fun verifyNoInsert() {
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
}
