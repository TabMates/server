package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.RecurringSeriesChangedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidRecurringRuleException
import de.tabmates.server.groups.domain.exception.RecurringEntriesDisabledException
import de.tabmates.server.groups.domain.exception.RecurringSeriesNotFoundException
import de.tabmates.server.groups.domain.exception.TooManyActiveSeriesException
import de.tabmates.server.groups.domain.model.EntryType
import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import de.tabmates.server.groups.domain.model.RecurringSeries
import de.tabmates.server.groups.domain.model.RecurringTemplate
import de.tabmates.server.groups.domain.model.Split
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.infra.config.RecurringEntriesConfig
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.RecurringExceptionEntity
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import de.tabmates.server.groups.infra.database.entities.RecurringSeriesEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.RecurrenceFrequencyDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringTemplateSplitRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the server will and will not accept as a standing instruction to write into a shared ledger.
 *
 * Uses a real [TabEntryService] rather than a mock so the shared validators are genuinely exercised
 * — the point of reusing them is that a template and a one-off entry cannot drift apart.
 */
class RecurringSeriesServiceTest {
    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)
    private val recurringRuleRepository = mockk<RecurringRuleRepository>(relaxed = true)
    private val recurringTemplateSplitRepository = mockk<RecurringTemplateSplitRepository>(relaxed = true)
    private val recurringExceptionRepository = mockk<RecurringExceptionRepository>(relaxed = true)
    private val groupRepository = mockk<GroupRepository>(relaxed = true)
    private val groupParticipantRepository = mockk<GroupParticipantRepository>(relaxed = true)
    private val tabEntryRepository = mockk<TabEntryRepository>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)

    /** The route to the broker, and from there to FCM. Held here so a test can assert it is unused. */
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val config = RecurringEntriesConfig(enabled = true)

    private val tabEntryService =
        TabEntryService(
            groupRepository = groupRepository,
            groupParticipantRepository = groupParticipantRepository,
            tabEntryRepository = tabEntryRepository,
            tabEntryHistoryRepository = mockk<TabEntryHistoryRepository>(relaxed = true),
            applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true),
            eventPublisher = eventPublisher,
            tabEntrySplitRepository = mockk<TabEntrySplitRepository>(relaxed = true),
            groupActivityService = mockk<GroupActivityService>(relaxed = true),
            recurringSeriesRepository = recurringSeriesRepository,
        )

    private val service =
        RecurringSeriesService(
            recurringSeriesRepository = recurringSeriesRepository,
            recurringRuleRepository = recurringRuleRepository,
            recurringTemplateSplitRepository = recurringTemplateSplitRepository,
            recurringExceptionRepository = recurringExceptionRepository,
            groupRepository = groupRepository,
            groupParticipantRepository = groupParticipantRepository,
            tabEntryRepository = tabEntryRepository,
            tabEntryService = tabEntryService,
            config = config,
            applicationEventPublisher = applicationEventPublisher,
        )

    private val groupId = UUID.randomUUID()
    private val seriesId = UUID.randomUUID()
    private val ownerId = UUID.randomUUID()
    private val memberId = UUID.randomUUID()
    private val outsiderId = UUID.randomUUID()
    private val today = LocalDate.now(ZoneOffset.UTC)

    private fun participant(userId: UUID) =
        GroupParticipantEntity(
            userId = userId,
            username = "u-$userId",
            email = "$userId@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private val owner = participant(ownerId)
    private val member = participant(memberId)

    init {
        every { groupRepository.findGroupById(groupId, any()) } returns
            GroupEntity(
                id = groupId,
                title = "g",
                defaultCurrency = Currency.getInstance("EUR"),
                creator = owner,
                participants = setOf(owner, member),
                inviteToken = "tok",
            )
        every { groupParticipantRepository.findById(ownerId) } returns Optional.of(owner)
        every { recurringSeriesRepository.countByCreatedByUserIdAndIsActiveTrue(any()) } returns 0
        every { recurringRuleRepository.findLatestBySeriesId(any()) } returns storedRule()
        // The list path batches instead: one query for the group's rules, newest revision picked
        // per series in memory.
        every { recurringRuleRepository.findAllBySeriesIdIn(any()) } returns listOf(storedRule())
    }

    private fun template(
        entryType: EntryType = EntryType.EXPENSE,
        amount: BigDecimal = BigDecimal("100.00"),
        paidByUserId: UUID = ownerId,
        receivedByUserId: UUID? = null,
        splits: List<TabEntrySplit> = listOf(split(ownerId, "50.00"), split(memberId, "50.00")),
        startDate: LocalDate = today.plusDays(1),
        untilDate: LocalDate? = null,
        occurrenceCount: Int? = null,
        interval: Int = 1,
    ) = RecurringTemplate(
        entryType = entryType,
        title = "Rent",
        description = "",
        amount = amount,
        currency = Currency.getInstance("EUR"),
        exchangeRate = null,
        paidByUserId = paidByUserId,
        receivedByUserId = receivedByUserId,
        splits = splits,
        frequency = RecurrenceFrequency.MONTHLY,
        interval = interval,
        startDate = startDate,
        untilDate = untilDate,
        occurrenceCount = occurrenceCount,
    )

    private fun split(
        participantId: UUID,
        resolvedAmount: String,
    ) = TabEntrySplit(
        id = null,
        participantId = participantId,
        participant = null,
        split = Split.Equal,
        resolvedAmount = BigDecimal(resolvedAmount),
    )

    private fun storedSeries(
        isActive: Boolean = true,
        needsAttention: Boolean = false,
    ) = RecurringSeriesEntity(
        id = seriesId,
        groupId = groupId,
        entryType = EntryTypeDatabase.EXPENSE,
        isActive = isActive,
        needsAttention = needsAttention,
        createdByUserId = ownerId,
        createdBy = owner,
        updatedAt = Instant.EPOCH,
    )

    private fun storedRule(
        startDate: LocalDate = today.plusDays(1),
        occurrenceCount: Int? = null,
    ) = RecurringRuleEntity(
        id = UUID.randomUUID(),
        seriesId = seriesId,
        sequenceNo = 0,
        title = "Rent",
        description = "",
        amount = BigDecimal("100.00"),
        currency = Currency.getInstance("EUR"),
        paidByUserId = ownerId,
        paidBy = owner,
        freq = RecurrenceFrequencyDatabase.MONTHLY,
        intervalCount = 1,
        startDate = startDate,
        occurrenceCount = occurrenceCount,
        createdByUserId = ownerId,
        createdBy = owner,
    )

    private fun create(recurringTemplate: RecurringTemplate = template()) =
        service.createSeries(groupId, ownerId, recurringTemplate)

    // region feature flag

    @Test
    fun `every mutating path refuses while the feature is off`() {
        config.enabled = false

        assertThrows<RecurringEntriesDisabledException> { create() }
        assertThrows<RecurringEntriesDisabledException> { service.endSeries(seriesId, ownerId) }
        assertThrows<RecurringEntriesDisabledException> {
            service.skipOccurrence(seriesId, today.plusDays(5), ownerId)
        }
        assertThrows<RecurringEntriesDisabledException> {
            service.updateThisAndFuture(seriesId, ownerId, today.plusDays(5), template())
        }
    }

    // endregion

    // region quota

    /**
     * Its own exception, not [InvalidRecurringRuleException]: the template is fine and the account is
     * full, and a client showing "fix this field" for that sends the member to the wrong screen.
     */
    @Test
    fun `a member at the active-series limit cannot create another`() {
        config.maxActiveSeriesPerUser = 3
        every { recurringSeriesRepository.countByCreatedByUserIdAndIsActiveTrue(ownerId) } returns 3

        val error = assertThrows<TooManyActiveSeriesException> { create() }

        // Carried rather than only spelled into the message, so a client can render "3 of 3 used".
        assertEquals(3, error.limit)
        assertTrue(error.message!!.contains("3"))
        verify { recurringRuleRepository wasNot Called }
    }

    @Test
    fun `a member below the limit can create`() {
        config.maxActiveSeriesPerUser = 3
        every { recurringSeriesRepository.countByCreatedByUserIdAndIsActiveTrue(ownerId) } returns 2

        create()

        verify(exactly = 1) { recurringSeriesRepository.insertWithId(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `only active series count towards the limit`() {
        create()

        // Ending a series has to free its slot, or a member burns through the quota permanently.
        verify(exactly = 1) { recurringSeriesRepository.countByCreatedByUserIdAndIsActiveTrue(ownerId) }
    }

    // endregion

    // region template validation

    @Test
    fun `a schedule may not start in the past`() {
        assertThrows<InvalidRecurringRuleException> {
            create(template(startDate = today.minusDays(30)))
        }
    }

    @Test
    fun `a start date one day behind the server is accepted for timezone slack`() {
        create(template(startDate = today.minusDays(1)))

        verify(exactly = 1) { recurringSeriesRepository.insertWithId(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a schedule cannot end both on a date and after a count`() {
        assertThrows<InvalidRecurringRuleException> {
            create(template(untilDate = today.plusYears(1), occurrenceCount = 12))
        }
    }

    @Test
    fun `interval must be positive`() {
        assertThrows<InvalidRecurringRuleException> { create(template(interval = 0)) }
    }

    @Test
    fun `the payer must be a group member`() {
        assertThrows<InvalidRecurringRuleException> { create(template(paidByUserId = outsiderId)) }
    }

    @Test
    fun `a split participant must be a group member`() {
        assertThrows<InvalidRecurringRuleException> {
            create(template(splits = listOf(split(ownerId, "50.00"), split(outsiderId, "50.00"))))
        }
    }

    @Test
    fun `splits must reconcile to the amount, on the same terms a one-off entry gets`() {
        assertThrows<InvalidRecurringRuleException> {
            create(template(splits = listOf(split(ownerId, "50.00"), split(memberId, "10.00"))))
        }
    }

    @Test
    fun `an expense must have splits`() {
        assertThrows<InvalidRecurringRuleException> { create(template(splits = emptyList())) }
    }

    @Test
    fun `an expense must not name a receiver`() {
        assertThrows<InvalidRecurringRuleException> { create(template(receivedByUserId = memberId)) }
    }

    @Test
    fun `a settlement needs a receiver, no splits, and two different people`() {
        assertThrows<InvalidRecurringRuleException> {
            create(template(entryType = EntryType.SETTLEMENT, splits = emptyList()))
        }
        assertThrows<InvalidRecurringRuleException> {
            create(
                template(
                    entryType = EntryType.SETTLEMENT,
                    receivedByUserId = ownerId,
                    splits = emptyList(),
                ),
            )
        }
        assertThrows<InvalidRecurringRuleException> {
            create(template(entryType = EntryType.SETTLEMENT, receivedByUserId = memberId))
        }
    }

    @Test
    fun `a valid settlement schedule is accepted`() {
        create(
            template(
                entryType = EntryType.SETTLEMENT,
                receivedByUserId = memberId,
                splits = emptyList(),
            ),
        )

        verify(exactly = 1) { recurringSeriesRepository.insertWithId(any(), any(), any(), any(), any(), any()) }
    }

    // endregion

    // region idempotency

    @Test
    fun `re-creating with the same id returns the existing series instead of a second one`() {
        // Unlocked on purpose: the replay only reads a committed row and mutates nothing.
        val existing = storedSeries()
        every { recurringSeriesRepository.findById(seriesId) } returns Optional.of(existing)

        service.createSeries(groupId, ownerId, template(), seriesId)

        verify(exactly = 0) { recurringSeriesRepository.insertWithId(any(), any(), any(), any(), any(), any()) }
    }

    /**
     * `save` is wrong here and fails in a way no mock reproduces: the id column is `@GeneratedValue`,
     * so Spring Data reads a caller-supplied id as "not new" and merges instead of persisting, and
     * merging a row that does not exist yet throws `StaleObjectStateException`. Since every real
     * client sends its own id — that is the whole point of the replay path above — the endpoint was
     * a 500 for all of them. Structural, because mockk cannot tell merge from persist.
     */
    @Test
    fun `a create under a caller-supplied id inserts that id rather than saving`() {
        every { recurringSeriesRepository.findById(seriesId) } returns Optional.empty()

        service.createSeries(groupId, ownerId, template(), seriesId)

        verify(exactly = 1) {
            recurringSeriesRepository.insertWithId(
                id = seriesId,
                groupId = groupId,
                entryType = EntryTypeDatabase.EXPENSE.name,
                createdByUserId = ownerId,
                createdAt = any(),
                updatedAt = any(),
            )
        }
        verify(exactly = 0) { recurringSeriesRepository.save(any()) }
    }

    /**
     * The replay answers from stored state before anything is validated, on an id the caller chose.
     * Unscoped, it returns any schedule's title, amounts and participants to whoever names its id.
     */
    @Test
    fun `a replay id belonging to another group is refused, not answered`() {
        val otherGroupId = UUID.randomUUID()
        every { recurringSeriesRepository.findById(seriesId) } returns Optional.of(storedSeries())
        every { groupRepository.findGroupById(otherGroupId, any()) } returns
            GroupEntity(
                id = otherGroupId,
                title = "other",
                defaultCurrency = Currency.getInstance("EUR"),
                creator = owner,
                participants = setOf(owner),
                inviteToken = "tok2",
            )

        assertThrows<RecurringSeriesNotFoundException> {
            service.createSeries(otherGroupId, ownerId, template(), seriesId)
        }
    }

    @Test
    fun `a replay refuses a caller who is not in the group`() {
        every { recurringSeriesRepository.findById(seriesId) } returns Optional.of(storedSeries())
        every { groupRepository.findGroupById(groupId, outsiderId) } returns null

        assertThrows<GroupNotFoundException> {
            service.createSeries(groupId, outsiderId, template(), seriesId)
        }
    }

    // endregion

    // region skipping

    @Test
    fun `only a future occurrence can be skipped`() {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()

        assertThrows<InvalidRecurringRuleException> {
            service.skipOccurrence(seriesId, today.minusDays(1), ownerId)
        }
    }

    @Test
    fun `an already materialized occurrence is deleted, not skipped`() {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { tabEntryRepository.findByRecurringSlot(seriesId, any()) } returns mockk(relaxed = true)

        val error =
            assertThrows<InvalidRecurringRuleException> {
                service.skipOccurrence(seriesId, today.plusDays(5), ownerId)
            }

        assertTrue(error.message!!.contains("delete"))
    }

    @Test
    fun `skipping the same date twice is a no-op`() {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { tabEntryRepository.findByRecurringSlot(seriesId, any()) } returns null
        every {
            recurringExceptionRepository.existsBySeriesIdAndOccurrenceDate(seriesId, any())
        } returns true

        service.skipOccurrence(seriesId, today.plusDays(5), ownerId)

        verify(exactly = 0) { recurringExceptionRepository.save(any()) }
    }

    // endregion

    // region ending and editing

    @Test
    fun `ending a series deactivates it and leaves its entries alone`() {
        val series = storedSeries()
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns series

        service.endSeries(seriesId, ownerId)

        assertFalse(series.isActive)
        verify(exactly = 0) { tabEntryRepository.delete(any()) }
    }

    @Test
    fun `ending an already ended series is a no-op`() {
        val series = storedSeries(isActive = false)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns series

        service.endSeries(seriesId, ownerId)

        assertEquals(Instant.EPOCH, series.updatedAt)
    }

    @Test
    fun `an edit must take effect in the future`() {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()

        assertThrows<InvalidRecurringRuleException> {
            service.updateThisAndFuture(seriesId, ownerId, today, template(startDate = today))
        }
    }

    @Test
    fun `an edit must land on a date the schedule actually produces`() {
        val start = today.plusDays(1)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns storedRule(start)

        // Monthly from `start`, so `start.plusDays(3)` is not a slot — accepting it would silently
        // re-anchor the rhythm to whatever day the edit screen was opened.
        assertThrows<InvalidRecurringRuleException> {
            service.updateThisAndFuture(
                seriesId,
                ownerId,
                start.plusDays(3),
                template(startDate = start.plusDays(3)),
            )
        }
    }

    @Test
    fun `an edit closes the current revision and opens the next one`() {
        val start = today.plusDays(1)
        val series = storedSeries(needsAttention = true)
        val currentRule = storedRule(start)
        val effectiveFrom = start.plusMonths(1)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns series
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns currentRule

        service.updateThisAndFuture(seriesId, ownerId, effectiveFrom, template(startDate = effectiveFrom))

        assertEquals(effectiveFrom.minusDays(1), currentRule.untilDate)
        verify(exactly = 1) {
            recurringRuleRepository.insertWithId(
                id = any(),
                seriesId = seriesId,
                sequenceNo = 1,
                title = any(),
                description = any(),
                amount = any(),
                currency = any(),
                exchangeRate = any(),
                paidByUserId = any(),
                receivedByUserId = any(),
                freq = any(),
                intervalCount = any(),
                startDate = effectiveFrom,
                untilDate = any(),
                occurrenceCount = any(),
                createdByUserId = ownerId,
            )
        }
        // Repairing the template is the only thing that un-parks a series.
        assertFalse(series.needsAttention)
    }

    /**
     * `recurring_rules_end_check` allows a rule one kind of end. Closing a count-bounded revision by
     * stamping `until_date` on it without dropping the count violates that constraint on flush, so
     * every edit of a "for N occurrences" schedule came back a 500.
     */
    @Test
    fun `closing a count-bounded revision drops its count`() {
        val start = today.plusDays(1)
        val currentRule = storedRule(start, occurrenceCount = 12)
        val effectiveFrom = start.plusMonths(1)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns currentRule

        service.updateThisAndFuture(seriesId, ownerId, effectiveFrom, template(startDate = effectiveFrom))

        assertEquals(effectiveFrom.minusDays(1), currentRule.untilDate)
        assertNull(currentRule.occurrenceCount)
    }

    @Test
    fun `a series' entry type cannot be changed by an edit`() {
        val start = today.plusDays(1)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns storedRule(start)
        val effectiveFrom = start.plusMonths(1)

        assertThrows<InvalidRecurringRuleException> {
            service.updateThisAndFuture(
                seriesId,
                ownerId,
                effectiveFrom,
                template(
                    entryType = EntryType.SETTLEMENT,
                    receivedByUserId = memberId,
                    splits = emptyList(),
                    startDate = effectiveFrom,
                ),
            )
        }
    }

    // endregion

    // region skips on the wire

    private fun storedException(occurrenceDate: LocalDate) =
        RecurringExceptionEntity(
            seriesId = seriesId,
            occurrenceDate = occurrenceDate,
            createdByUserId = ownerId,
        )

    /**
     * Nothing else reports a skip back. A client renders a due-but-unwritten occurrence as a
     * placeholder, so a skip it cannot see becomes a placeholder that never resolves — no entry is
     * ever written for that slot — and it sits in the list and in the balance indefinitely.
     */
    @Test
    fun `a group's schedules carry the dates that were skipped`() {
        val skipped = today.plusDays(5)
        every { recurringSeriesRepository.findAllByGroupId(groupId) } returns listOf(storedSeries())
        every { recurringExceptionRepository.findAllBySeriesIdIn(setOf(seriesId)) } returns
            listOf(storedException(skipped))

        val series = service.getSeriesForGroup(groupId, ownerId)

        assertEquals(listOf(skipped), series.single().skippedOccurrenceDates)
    }

    @Test
    fun `past skips are shipped too, because a skipped slot is still consumed`() {
        val old = today.minusMonths(6)
        val upcoming = today.plusDays(5)
        every { recurringSeriesRepository.findAllByGroupId(groupId) } returns listOf(storedSeries())
        every { recurringExceptionRepository.findAllBySeriesIdIn(setOf(seriesId)) } returns
            listOf(storedException(upcoming), storedException(old))

        val series = service.getSeriesForGroup(groupId, ownerId)

        // Ascending, and the old one kept: dropping it would leave a client unable to tell it from a
        // slot that was never skipped, and a COUNT series would be projected past its real end.
        assertEquals(listOf(old, upcoming), series.single().skippedOccurrenceDates)
    }

    @Test
    fun `a group's rules and skips are fetched in one query each, not one per series`() {
        every { recurringSeriesRepository.findAllByGroupId(groupId) } returns
            listOf(storedSeries(), storedSeries(), storedSeries())

        service.getSeriesForGroup(groupId, ownerId)

        verify(exactly = 1) { recurringExceptionRepository.findAllBySeriesIdIn(any()) }
        verify(exactly = 0) { recurringExceptionRepository.findAllBySeriesId(any()) }
        verify(exactly = 1) { recurringRuleRepository.findAllBySeriesIdIn(any()) }
        verify(exactly = 0) { recurringRuleRepository.findLatestBySeriesId(any()) }
    }

    // endregion

    // region broadcasting

    private fun stubMutablePaths() {
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { tabEntryRepository.findByRecurringSlot(seriesId, any()) } returns null
        every { recurringExceptionRepository.save(any()) } answers { firstArg() }
    }

    private fun publishedSeries(): List<RecurringSeries> {
        val events = mutableListOf<RecurringSeriesChangedEvent>()
        verify { applicationEventPublisher.publishEvent(capture(events)) }
        return events.map { it.series }
    }

    /**
     * A schedule governs what every member's screen projects, not just the editor's. Without this
     * frame the change reaches everyone else only on their next sync — for a client holding a healthy
     * socket, its next reconnect.
     */
    @Test
    fun `creating a schedule tells the rest of the group`() {
        // Against what was returned rather than a fixed id: with no id from the caller the service
        // mints one itself, and the point here is that the broadcast carries the series that was
        // just created.
        val created = create()

        val series = publishedSeries().single()
        assertEquals(created.id, series.id)
        assertEquals(groupId, series.groupId)
    }

    @Test
    fun `a replayed create announces the series again`() {
        // The broadcast the original create sent is exactly what a client retrying after a dropped
        // response may have missed.
        every { recurringSeriesRepository.findById(seriesId) } returns Optional.of(storedSeries())

        service.createSeries(groupId, ownerId, template(), seriesId)

        assertEquals(seriesId, publishedSeries().single().id)
    }

    @Test
    fun `an edit announces the schedule that replaced the old one`() {
        val start = today.plusDays(1)
        val effectiveFrom = start.plusMonths(1)
        stubMutablePaths()
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns storedRule(start)

        service.updateThisAndFuture(seriesId, ownerId, effectiveFrom, template(startDate = effectiveFrom))

        assertEquals(seriesId, publishedSeries().single().id)
    }

    @Test
    fun `a skip announces the schedule with that date already on it`() {
        val skipped = today.plusDays(5)
        stubMutablePaths()
        // Read back after the insert rather than appended in memory, so the frame carries the same
        // set the next sync would return.
        every { recurringExceptionRepository.findAllBySeriesId(seriesId) } returns
            listOf(storedException(skipped))

        service.skipOccurrence(seriesId, skipped, ownerId)

        assertEquals(listOf(skipped), publishedSeries().single().skippedOccurrenceDates)
    }

    @Test
    fun `an unskip announces the schedule`() {
        stubMutablePaths()
        every {
            recurringExceptionRepository.deleteBySeriesIdAndOccurrenceDate(seriesId, any())
        } returns 1

        service.unskipOccurrence(seriesId, today.plusDays(5), ownerId)

        assertEquals(seriesId, publishedSeries().single().id)
    }

    @Test
    fun `ending a schedule announces it as inactive`() {
        stubMutablePaths()

        service.endSeries(seriesId, ownerId)

        assertFalse(publishedSeries().single().isActive)
    }

    /** A frame that says nothing changed is noise every member's socket has to carry. */
    @Test
    fun `paths that change nothing announce nothing`() {
        stubMutablePaths()
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns
            storedSeries(isActive = false)
        every {
            recurringExceptionRepository.existsBySeriesIdAndOccurrenceDate(seriesId, any())
        } returns true
        every {
            recurringExceptionRepository.deleteBySeriesIdAndOccurrenceDate(seriesId, any())
        } returns 0

        service.skipOccurrence(seriesId, today.plusDays(5), ownerId)
        service.unskipOccurrence(seriesId, today.plusDays(5), ownerId)
        service.endSeries(seriesId, ownerId)

        verify(exactly = 0) {
            applicationEventPublisher.publishEvent(any<RecurringSeriesChangedEvent>())
        }
    }

    /**
     * The broker is the route to FCM and the notification stream. A schedule edit belongs on an open
     * screen, not on everyone's lock screen — the same call [TabEntryService.materializeOccurrence]
     * makes for the entries a schedule produces.
     */
    @Test
    fun `a schedule change never reaches the broker`() {
        stubMutablePaths()

        create()
        service.endSeries(seriesId, ownerId)

        verify { eventPublisher wasNot Called }
    }

    // endregion

    // region locking

    /**
     * The lock is the only thing serialising two members editing one schedule: every path here is
     * read-then-write and `RecurringSeriesEntity` has no `@Version`. Without it two concurrent
     * "this and future" edits both read the newest `sequence_no` and both insert the next one, which
     * `uq_recurring_rules_series_sequence` rejects — the second member gets a 500 — and both write
     * `until_date` on the rule they are closing, so one edit vanishes. Unlockable in a unit test, so
     * what is asserted is that the locking load is the one being used.
     */
    @Test
    fun `every mutating path loads the series with its row locked`() {
        val start = today.plusDays(1)
        val effectiveFrom = start.plusMonths(1)
        every { recurringSeriesRepository.findByIdForUpdate(seriesId) } returns storedSeries()
        every { recurringRuleRepository.findLatestBySeriesId(seriesId) } returns storedRule(start)
        every { tabEntryRepository.findByRecurringSlot(seriesId, any()) } returns null
        // A relaxed mock hands back a bare Object, which the save's return type rejects.
        every { recurringExceptionRepository.save(any()) } answers { firstArg() }

        service.updateThisAndFuture(seriesId, ownerId, effectiveFrom, template(startDate = effectiveFrom))
        service.skipOccurrence(seriesId, today.plusDays(5), ownerId)
        service.unskipOccurrence(seriesId, today.plusDays(5), ownerId)
        service.endSeries(seriesId, ownerId)

        verify(exactly = 4) { recurringSeriesRepository.findByIdForUpdate(seriesId) }
        verify(exactly = 0) { recurringSeriesRepository.findById(any()) }
    }

    // endregion
}
