package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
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
import kotlin.test.assertEquals

/**
 * Settlement creation/update rules. Settlements may be recorded by any group member on behalf of
 * any payer→receiver pair (e.g. managing placeholder members who never claimed their invite), so
 * the membership and amount checks below are the only guard rails — they must hold.
 */
class TabEntrySettlementServiceTest {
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

    private val recorder = participant(recorderId, "recorder")
    private val payer = participant(payerId, "payer")
    private val receiver = participant(receiverId, "receiver")
    private val outsider = participant(outsiderId, "outsider")

    private fun group(): GroupEntity =
        GroupEntity(
            id = groupId,
            title = "g",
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

    private fun mockHappyPath() {
        every { groupRepository.findGroupById(groupId, recorderId) } returns group()
        every { groupParticipantRepository.findById(recorderId) } returns Optional.of(recorder)
        every { groupParticipantRepository.findById(payerId) } returns Optional.of(payer)
        every { groupParticipantRepository.findById(receiverId) } returns Optional.of(receiver)
        // First lookup is the idempotency check (miss), second one loads the inserted row.
        every { tabEntryRepository.findById(entryId) } returns
            Optional.empty() andThen Optional.of(settlementEntity())
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
    }

    private fun addSettlement(
        creatorId: UUID = recorderId,
        paidByUserId: UUID = payerId,
        receivedByUserId: UUID = receiverId,
        amount: BigDecimal = BigDecimal("10.00"),
    ) = service.addSettlement(
        groupId = groupId,
        creatorId = creatorId,
        paidByUserId = paidByUserId,
        receivedByUserId = receivedByUserId,
        title = "Settlement",
        description = "",
        amount = amount,
        currency = Currency.getInstance("EUR"),
        entryDate = LocalDate.now(),
        tabEntryId = entryId,
    )

    @Test
    fun `recording a settlement on behalf of another member succeeds`() {
        mockHappyPath()

        val result = addSettlement()

        assertEquals(recorderId, result.creator.userId)
        verify(exactly = 1) {
            tabEntryRepository.insertWithId(
                id = entryId,
                title = "Settlement",
                description = "",
                amount = BigDecimal("10.00"),
                currency = "EUR",
                exchangeRate = null,
                entryType = EntryTypeDatabase.SETTLEMENT.name,
                entryDate = any(),
                groupId = groupId,
                creatorId = recorderId,
                paidByUserId = payerId,
                receivedByUserId = receiverId,
                lastModifiedByUserId = recorderId,
            )
        }
        verify(exactly = 1) { tabEntryHistoryRepository.save(any()) }
    }

    @Test
    fun `settlement amount of zero is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> { addSettlement(amount = BigDecimal.ZERO) }
        verifyNoInsert()
    }

    @Test
    fun `negative settlement amount is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> { addSettlement(amount = BigDecimal("-5.00")) }
        verifyNoInsert()
    }

    @Test
    fun `settlement where payer equals receiver is rejected`() {
        mockHappyPath()

        assertThrows<InvalidTabEntryException> { addSettlement(receivedByUserId = payerId) }
        verifyNoInsert()
    }

    @Test
    fun `settlement payer outside the group is rejected`() {
        mockHappyPath()
        every { groupParticipantRepository.findById(outsiderId) } returns Optional.of(outsider)

        assertThrows<InvalidTabEntryException> { addSettlement(paidByUserId = outsiderId) }
        verifyNoInsert()
    }

    @Test
    fun `settlement with unknown payer id throws participant not found`() {
        mockHappyPath()
        every { groupParticipantRepository.findById(outsiderId) } returns Optional.empty()

        assertThrows<GroupParticipantNotFoundException> { addSettlement(paidByUserId = outsiderId) }
        verifyNoInsert()
    }

    @Test
    fun `settlement receiver outside the group is rejected`() {
        mockHappyPath()
        every { groupParticipantRepository.findById(outsiderId) } returns Optional.of(outsider)

        assertThrows<InvalidTabEntryException> { addSettlement(receivedByUserId = outsiderId) }
        verifyNoInsert()
    }

    @Test
    fun `recorder who is not a group member cannot record settlements`() {
        mockHappyPath()
        every { groupRepository.findGroupById(groupId, outsiderId) } returns null

        assertThrows<GroupNotFoundException> { addSettlement(creatorId = outsiderId) }
        verifyNoInsert()
    }

    @Test
    fun `settlement update with non-positive amount is rejected`() {
        val entry = settlementEntity()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupParticipantRepository.findById(recorderId) } returns Optional.of(recorder)
        every { groupRepository.findGroupById(groupId, recorderId) } returns group()

        assertThrows<InvalidTabEntryException> {
            service.updateSettlement(
                tabEntryId = entryId,
                modifiedByUserId = recorderId,
                amount = BigDecimal.ZERO,
            )
        }
        verify(exactly = 0) { tabEntryRepository.save(any()) }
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
