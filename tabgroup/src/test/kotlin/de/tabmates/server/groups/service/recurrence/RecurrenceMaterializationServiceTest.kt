package de.tabmates.server.groups.service.recurrence

import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.recurrence.ExchangeRateResolver
import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.RecurringExceptionEntity
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.RecurringSeriesEntity
import de.tabmates.server.groups.infra.database.entities.RecurringTemplateSplitEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.RecurrenceFrequencyDatabase
import de.tabmates.server.groups.infra.database.entities.types.SplitType
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.service.OccurrenceWrite
import de.tabmates.server.groups.service.TabEntryService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Orchestration around the occurrence generator: who is allowed to run, what stops a run, and that
 * the cursor always moves with the entries it wrote. The date arithmetic itself is covered by
 * `RecurringOccurrenceGeneratorTest`.
 */
class RecurrenceMaterializationServiceTest {
    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)
    private val recurringRuleRepository = mockk<RecurringRuleRepository>(relaxed = true)
    private val recurringExceptionRepository = mockk<RecurringExceptionRepository>(relaxed = true)
    private val groupRepository = mockk<GroupRepository>(relaxed = true)
    private val tabEntryService = mockk<TabEntryService>(relaxed = true)
    private val exchangeRateResolver = mockk<ExchangeRateResolver>(relaxed = true)
    private val entityManager = mockk<EntityManager>()
    private val lockQuery = mockk<Query>()
    private val config = RecurringEntriesConfig(enabled = true)

    private val service =
        RecurrenceMaterializationService(
            recurringSeriesRepository = recurringSeriesRepository,
            recurringRuleRepository = recurringRuleRepository,
            recurringExceptionRepository = recurringExceptionRepository,
            groupRepository = groupRepository,
            tabEntryService = tabEntryService,
            exchangeRateResolver = exchangeRateResolver,
            entityManager = entityManager,
            config = config,
        )

    init {
        // Left relaxed, every slot would report `created = false` and the write counts below would
        // all read zero. The default here is the ordinary case: the slot was free and a row was written.
        every { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) } returns
            OccurrenceWrite(mockk(relaxed = true), created = true)
    }

    private val seriesId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val ownerId = UUID.randomUUID()
    private val memberId = UUID.randomUUID()

    private val owner = participant(ownerId)
    private val member = participant(memberId)

    private fun participant(userId: UUID) =
        GroupParticipantEntity(
            userId = userId,
            username = "u-$userId",
            email = "$userId@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private fun group(participants: Set<GroupParticipantEntity> = setOf(owner, member)) =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = owner,
            participants = participants,
            inviteToken = "tok",
        )

    private fun series(
        isActive: Boolean = true,
        needsAttention: Boolean = false,
        entryType: EntryTypeDatabase = EntryTypeDatabase.EXPENSE,
    ) = RecurringSeriesEntity(
        id = seriesId,
        groupId = groupId,
        entryType = entryType,
        isActive = isActive,
        needsAttention = needsAttention,
        createdByUserId = ownerId,
        createdBy = owner,
        updatedAt = Instant.EPOCH,
    )

    private fun rule(
        startDate: LocalDate = LocalDate.of(2026, 1, 1),
        freq: RecurrenceFrequencyDatabase = RecurrenceFrequencyDatabase.DAILY,
        occurrenceCount: Int? = null,
        untilDate: LocalDate? = null,
        materializedSlotCount: Int = 0,
        paidByUserId: UUID = ownerId,
        splitParticipantIds: List<UUID> = listOf(ownerId, memberId),
    ): RecurringRuleEntity {
        val ruleId = UUID.randomUUID()
        return RecurringRuleEntity(
            id = ruleId,
            seriesId = seriesId,
            sequenceNo = 0,
            title = "Rent",
            description = "",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            paidByUserId = paidByUserId,
            paidBy = owner,
            freq = freq,
            intervalCount = 1,
            startDate = startDate,
            untilDate = untilDate,
            occurrenceCount = occurrenceCount,
            materializedSlotCount = materializedSlotCount,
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
                            resolvedAmount = BigDecimal("5.00"),
                        )
                    }.toMutableList(),
        )
    }

    private fun givenLockAcquired(acquired: Boolean = true) {
        every { entityManager.createNativeQuery(any<String>()) } returns lockQuery
        every { lockQuery.setParameter(any<String>(), any()) } returns lockQuery
        every { lockQuery.singleResult } returns acquired
    }

    private fun givenSeries(
        seriesEntity: RecurringSeriesEntity,
        ruleEntity: RecurringRuleEntity?,
        groupEntity: GroupEntity? = group(),
        exceptions: List<LocalDate> = emptyList(),
    ) {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns seriesEntity
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns ruleEntity
        every { groupRepository.findById(groupId) } returns Optional.ofNullable(groupEntity)
        every { recurringExceptionRepository.findAllBySeriesId(seriesId) } returns
            exceptions.map {
                RecurringExceptionEntity(
                    seriesId = seriesId,
                    occurrenceDate = it,
                    createdByUserId = ownerId,
                )
            }
    }

    @Test
    fun `a contended lock writes nothing`() {
        givenLockAcquired(acquired = false)

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 5))

        assertIs<MaterializationOutcome.Skipped>(outcome)
        verify(exactly = 0) { recurringSeriesRepository.findByIdForUpdate(any()) }
        verify(exactly = 0) { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an inactive series writes nothing`() {
        givenLockAcquired()
        givenSeries(series(isActive = false), rule())

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 5))

        assertIs<MaterializationOutcome.Skipped>(outcome)
        verify(exactly = 0) { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a parked series writes nothing until a human repairs it`() {
        givenLockAcquired()
        givenSeries(series(needsAttention = true), rule())

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 5))

        assertIs<MaterializationOutcome.Skipped>(outcome)
        verify(exactly = 0) { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `every due occurrence is written and the cursor moves with them`() {
        val seriesEntity = series()
        val ruleEntity = rule()
        givenLockAcquired()
        givenSeries(seriesEntity, ruleEntity)

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        assertEquals(
            MaterializationOutcome.Materialized(3, alreadyPresent = 0, moreDue = false, seriesExhausted = false),
            outcome,
        )
        listOf(1, 2, 3).forEach { day ->
            verify(exactly = 1) {
                tabEntryService.materializeOccurrence(
                    rule = ruleEntity,
                    entryType = EntryType.EXPENSE,
                    groupId = groupId,
                    occurrenceDate = LocalDate.of(2026, 1, day),
                    exchangeRate = any(),
                )
            }
        }
        // Writing entries without moving the cursor would generate them all again tomorrow.
        assertEquals(3, ruleEntity.materializedSlotCount)
        assertTrue(seriesEntity.updatedAt > Instant.EPOCH)
    }

    @Test
    fun `a departed payer parks the series instead of writing to a non-member`() {
        val seriesEntity = series()
        givenLockAcquired()
        // The payer is no longer in the group's participant set.
        givenSeries(seriesEntity, rule(paidByUserId = ownerId), group(participants = setOf(member)))

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        val parked = assertIs<MaterializationOutcome.Parked>(outcome)
        assertTrue(ownerId in parked.departedParticipantIds)
        assertTrue(seriesEntity.needsAttention)
        verify(exactly = 0) { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a departed split participant parks the series too`() {
        val seriesEntity = series()
        givenLockAcquired()
        givenSeries(seriesEntity, rule(), group(participants = setOf(owner)))

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        val parked = assertIs<MaterializationOutcome.Parked>(outcome)
        assertEquals(setOf(memberId), parked.departedParticipantIds)
        assertTrue(seriesEntity.needsAttention)
    }

    @Test
    fun `a settlement ignores splits when checking membership`() {
        val seriesEntity = series(entryType = EntryTypeDatabase.SETTLEMENT)
        val ruleEntity = rule(splitParticipantIds = emptyList())
        ruleEntity.receivedByUserId = memberId
        givenLockAcquired()
        givenSeries(seriesEntity, ruleEntity)

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 1))

        assertIs<MaterializationOutcome.Materialized>(outcome)
        verify(exactly = 1) {
            tabEntryService.materializeOccurrence(
                rule = ruleEntity,
                entryType = EntryType.SETTLEMENT,
                groupId = groupId,
                occurrenceDate = LocalDate.of(2026, 1, 1),
                exchangeRate = any(),
            )
        }
    }

    @Test
    fun `a skipped date is not written but still consumes its slot`() {
        val ruleEntity = rule()
        givenLockAcquired()
        givenSeries(series(), ruleEntity, exceptions = listOf(LocalDate.of(2026, 1, 2)))

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        assertEquals(
            MaterializationOutcome.Materialized(2, alreadyPresent = 0, moreDue = false, seriesExhausted = false),
            outcome,
        )
        verify(exactly = 0) {
            tabEntryService.materializeOccurrence(any(), any(), any(), LocalDate.of(2026, 1, 2), any())
        }
        assertEquals(3, ruleEntity.materializedSlotCount)
    }

    @Test
    fun `reaching the rule's own limit deactivates the series`() {
        val seriesEntity = series()
        givenLockAcquired()
        givenSeries(seriesEntity, rule(occurrenceCount = 2))

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 30))

        assertEquals(
            MaterializationOutcome.Materialized(2, alreadyPresent = 0, moreDue = false, seriesExhausted = true),
            outcome,
        )
        assertFalse(seriesEntity.isActive)
    }

    @Test
    fun `hitting the run cap reports a backlog and leaves the series live`() {
        val seriesEntity = series()
        val ruleEntity = rule()
        givenLockAcquired()
        givenSeries(seriesEntity, ruleEntity)
        config.capOccurrences = 2

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 30))

        assertEquals(
            MaterializationOutcome.Materialized(2, alreadyPresent = 0, moreDue = true, seriesExhausted = false),
            outcome,
        )
        assertTrue(seriesEntity.isActive)
        // No flag is set for a capped run — the cursor alone is what the next run resumes from.
        assertFalse(seriesEntity.needsAttention)
        assertEquals(2, ruleEntity.materializedSlotCount)
    }

    @Test
    fun `each occurrence resolves a rate for its own date and falls back to the template rate`() {
        val ruleEntity = rule()
        ruleEntity.currency = Currency.getInstance("USD")
        ruleEntity.exchangeRate = BigDecimal("0.9100")
        givenLockAcquired()
        givenSeries(series(), ruleEntity)
        every {
            exchangeRateResolver.resolve(any(), any(), LocalDate.of(2026, 1, 1), any())
        } returns BigDecimal("0.9200")
        every {
            exchangeRateResolver.resolve(any(), any(), LocalDate.of(2026, 1, 2), any())
        } returns BigDecimal("0.9100")

        service.materializeSeries(seriesId, LocalDate.of(2026, 1, 2))

        verify(exactly = 1) {
            exchangeRateResolver.resolve(
                from = Currency.getInstance("USD"),
                to = Currency.getInstance("EUR"),
                date = LocalDate.of(2026, 1, 1),
                fallback = BigDecimal("0.9100"),
            )
        }
        verify(exactly = 1) {
            tabEntryService.materializeOccurrence(
                rule = ruleEntity,
                entryType = EntryType.EXPENSE,
                groupId = groupId,
                occurrenceDate = LocalDate.of(2026, 1, 1),
                exchangeRate = BigDecimal("0.9200"),
            )
        }
    }

    @Test
    fun `a slot that already holds an entry is reported apart from the ones written`() {
        val ruleEntity = rule()
        givenLockAcquired()
        givenSeries(series(), ruleEntity)
        // Someone got there first: a client promoted its offline placeholder, or the entry was
        // deleted and its slot stays claimed. Counting these as written would overstate the sweep.
        every {
            tabEntryService.materializeOccurrence(any(), any(), any(), LocalDate.of(2026, 1, 2), any())
        } returns OccurrenceWrite(mockk(relaxed = true), created = false)

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        assertEquals(
            MaterializationOutcome.Materialized(2, alreadyPresent = 1, moreDue = false, seriesExhausted = false),
            outcome,
        )
        // The slot is still consumed either way, so the cursor moves over all three.
        assertEquals(3, ruleEntity.materializedSlotCount)
    }

    @Test
    fun `a series whose group is gone writes nothing`() {
        givenLockAcquired()
        givenSeries(series(), rule(), groupEntity = null)

        val outcome = service.materializeSeries(seriesId, LocalDate.of(2026, 1, 3))

        assertIs<MaterializationOutcome.Skipped>(outcome)
        verify(exactly = 0) { tabEntryService.materializeOccurrence(any(), any(), any(), any(), any()) }
    }
}
