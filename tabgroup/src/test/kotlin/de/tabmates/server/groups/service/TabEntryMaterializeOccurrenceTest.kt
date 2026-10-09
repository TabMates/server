package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.TabEntryMaterializedEvent
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.RecurringTemplateSplitEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.RecurrenceFrequencyDatabase
import de.tabmates.server.groups.infra.database.entities.types.SplitType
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
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The write path for a generated occurrence.
 *
 * Two properties matter more than the rest and are asserted head-on: a generated entry is **silent**
 * (it must never reach the broker, and so never a push notification), and it converges on a single
 * row per slot no matter whether the sweeper or a client got there first.
 */
class TabEntryMaterializeOccurrenceTest {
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

    init {
        // A relaxed mock hands back a bare Object, which the history save's return type rejects.
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
    }

    private val groupId = UUID.randomUUID()
    private val seriesId = UUID.randomUUID()
    private val ownerId = UUID.randomUUID()
    private val memberId = UUID.randomUUID()
    private val occurrenceDate = LocalDate.of(2026, 9, 1)

    private val owner =
        GroupParticipantEntity(
            userId = ownerId,
            username = "owner",
            email = "owner@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private fun rule(splitParticipantIds: List<UUID> = listOf(ownerId, memberId)): RecurringRuleEntity {
        val ruleId = UUID.randomUUID()
        return RecurringRuleEntity(
            id = ruleId,
            seriesId = seriesId,
            sequenceNo = 0,
            title = "Rent",
            description = "monthly",
            amount = BigDecimal("800.00"),
            currency = Currency.getInstance("EUR"),
            paidByUserId = ownerId,
            paidBy = owner,
            freq = RecurrenceFrequencyDatabase.MONTHLY,
            intervalCount = 1,
            startDate = occurrenceDate,
            createdByUserId = ownerId,
            createdBy = owner,
            templateSplits =
                splitParticipantIds
                    .map {
                        RecurringTemplateSplitEntity(
                            id = UUID.randomUUID(),
                            ruleId = ruleId,
                            participantId = it,
                            splitType = SplitType.EQUAL,
                            value = BigDecimal.ZERO,
                            resolvedAmount = BigDecimal("400.00"),
                        )
                    }.toMutableList(),
        )
    }

    private fun storedEntity(
        id: UUID = UUID.randomUUID(),
        entryType: EntryTypeDatabase = EntryTypeDatabase.EXPENSE,
        receivedBy: GroupParticipantEntity? = null,
    ) = TabEntryEntity(
        id = id,
        title = "Rent",
        description = "monthly",
        amount = BigDecimal("800.00"),
        currency = Currency.getInstance("EUR"),
        entryType = entryType,
        entryDate = occurrenceDate,
        groupId = groupId,
        creatorId = ownerId,
        creator = owner,
        paidByUserId = ownerId,
        paidBy = owner,
        receivedByUserId = receivedBy?.userId,
        receivedBy = receivedBy,
        lastModifiedByUserId = ownerId,
        lastModifiedBy = owner,
        recurringSeriesId = seriesId,
        recurringOccurrenceDate = occurrenceDate,
    )

    private fun materialize(
        ruleEntity: RecurringRuleEntity = rule(),
        entryType: EntryType = EntryType.EXPENSE,
    ) = service.materializeOccurrence(
        rule = ruleEntity,
        entryType = entryType,
        groupId = groupId,
        occurrenceDate = occurrenceDate,
        exchangeRate = null,
    )

    @Test
    fun `a generated entry never reaches the broker`() {
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns null
        every { tabEntryRepository.findById(any()) } returns Optional.of(storedEntity())

        materialize()

        // The broker is the only route to FCM and the notification stream. Not publishing is the
        // entire mechanism behind "generated entries are silent" — there is no flag to get wrong.
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `a generated entry still announces itself to open group screens`() {
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns null
        every { tabEntryRepository.findById(any()) } returns Optional.of(storedEntity())

        materialize()

        verify(exactly = 1) {
            applicationEventPublisher.publishEvent(
                match<TabEntryMaterializedEvent> {
                    it.groupId == groupId && it.tabEntry.recurringSeriesId == seriesId
                },
            )
        }
    }

    @Test
    fun `an occupied slot returns the existing entry rather than inserting a second one`() {
        val existingId = UUID.randomUUID()
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns
            storedEntity(id = existingId)

        val result = materialize()

        // This is the convergence point: a client that rendered the occurrence offline and let the
        // user edit it may already have claimed this slot.
        assertEquals(existingId, result.entry.id)
        // Reported as not created, or the sweep's summary counts a row it never wrote.
        assertFalse(result.created)
        verify(exactly = 0) {
            tabEntryRepository.insertWithId(
                id = any(),
                title = any(),
                description = any(),
                amount = any(),
                currency = any(),
                exchangeRate = any(),
                entryType = any(),
                entryDate = any(),
                groupId = any(),
                creatorId = any(),
                paidByUserId = any(),
                receivedByUserId = any(),
                lastModifiedByUserId = any(),
                recurringSeriesId = any(),
                recurringOccurrenceDate = any(),
            )
        }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any<TabEntryMaterializedEvent>()) }
    }

    @Test
    fun `the entry is stamped with the slot it filled and credited to the series creator`() {
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns null
        every { tabEntryRepository.findById(any()) } returns Optional.of(storedEntity())

        val result = materialize()

        assertTrue(result.created)
        verify(exactly = 1) {
            tabEntryRepository.insertWithId(
                id = any(),
                title = "Rent",
                description = "monthly",
                amount = BigDecimal("800.00"),
                currency = "EUR",
                exchangeRate = null,
                entryType = EntryTypeDatabase.EXPENSE.name,
                entryDate = occurrenceDate,
                groupId = groupId,
                creatorId = ownerId,
                paidByUserId = ownerId,
                receivedByUserId = null,
                lastModifiedByUserId = ownerId,
                recurringSeriesId = seriesId,
                recurringOccurrenceDate = occurrenceDate,
            )
        }
    }

    @Test
    fun `template splits are copied into the occurrence`() {
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns null
        every { tabEntryRepository.findById(any()) } returns Optional.of(storedEntity())

        materialize()

        listOf(ownerId, memberId).forEach { participantId ->
            verify(exactly = 1) {
                tabEntrySplitRepository.insertWithId(
                    id = any(),
                    tabEntryId = any(),
                    participantId = participantId,
                    splitType = SplitType.EQUAL.name,
                    value = BigDecimal.ZERO,
                    resolvedAmount = BigDecimal("400.00"),
                )
            }
        }
    }

    @Test
    fun `a settlement occurrence carries its receiver and writes no splits`() {
        val ruleEntity = rule(splitParticipantIds = emptyList())
        ruleEntity.receivedByUserId = memberId
        every { tabEntryRepository.findByRecurringSlot(seriesId, occurrenceDate) } returns null
        every { tabEntryRepository.findById(any()) } returns
            Optional.of(
                storedEntity(
                    entryType = EntryTypeDatabase.SETTLEMENT,
                    receivedBy =
                        GroupParticipantEntity(
                            userId = memberId,
                            username = "member",
                            email = "member@x.test",
                            userType = UserTypeDatabase.REGISTERED,
                        ),
                ),
            )

        materialize(ruleEntity, EntryType.SETTLEMENT)

        verify(exactly = 1) {
            tabEntryRepository.insertWithId(
                id = any(),
                title = any(),
                description = any(),
                amount = any(),
                currency = any(),
                exchangeRate = any(),
                entryType = EntryTypeDatabase.SETTLEMENT.name,
                entryDate = any(),
                groupId = any(),
                creatorId = any(),
                paidByUserId = ownerId,
                receivedByUserId = memberId,
                lastModifiedByUserId = any(),
                recurringSeriesId = seriesId,
                recurringOccurrenceDate = occurrenceDate,
            )
        }
        verify(exactly = 0) {
            tabEntrySplitRepository.insertWithId(any(), any(), any(), any(), any(), any())
        }
    }
}
