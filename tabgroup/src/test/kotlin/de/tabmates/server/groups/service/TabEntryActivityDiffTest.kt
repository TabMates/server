package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.model.Split
import de.tabmates.server.groups.domain.model.TabEntrySplit
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.SplitType
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ENTRY_UPDATED diff. The client renders these rows as "changed the amount from X to Y", so a
 * field the user did not touch must produce no row at all, and the "from" value must be the state
 * before the edit — the entity is mutated in place, so capturing it late silently yields "X to X".
 */
class TabEntryActivityDiffTest {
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
    private val otherId = UUID.randomUUID()
    private val entryDate = LocalDate.of(2026, 1, 2)

    private fun participant(userId: UUID) =
        GroupParticipantEntity(
            userId = userId,
            username = "u-$userId",
            email = "$userId@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    private val creator = participant(creatorId)
    private val paidBy = participant(paidById)
    private val other = participant(otherId)

    private fun group() =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = creator,
            participants = setOf(creator, paidBy, other),
            inviteToken = "tok",
        )

    private fun expenseEntity() =
        TabEntryEntity(
            id = entryId,
            title = "old title",
            description = "old desc",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.EXPENSE,
            entryDate = entryDate,
            groupId = groupId,
            creatorId = creatorId,
            creator = creator,
            paidByUserId = paidById,
            paidBy = paidBy,
            lastModifiedByUserId = creatorId,
            lastModifiedBy = creator,
        ).apply {
            splits +=
                TabEntrySplitEntity(
                    id = UUID.randomUUID(),
                    tabEntryId = entryId,
                    participantId = paidById,
                    participant = paidBy,
                    splitType = SplitType.EXACT_AMOUNT,
                    value = BigDecimal("10.00"),
                    resolvedAmount = BigDecimal("10.00"),
                )
        }

    /** A 10.00 expense split equally three ways, stored the way the database hands it back: scale 4. */
    private fun expenseEntityWithEqualSplits() =
        expenseEntity().apply {
            splits.clear()
            listOf(creatorId, paidById, otherId).forEach { userId ->
                splits +=
                    TabEntrySplitEntity(
                        id = UUID.randomUUID(),
                        tabEntryId = entryId,
                        participantId = userId,
                        participant = listOf(creator, paidBy, other).first { it.userId == userId },
                        splitType = SplitType.EQUAL,
                        value = BigDecimal("0.0000"),
                        resolvedAmount = BigDecimal("3.3333"),
                    )
            }
        }

    /** What the client actually sends: `10.0 / 3` as a raw `Double`, unrounded. */
    private fun unroundedEqualSplits() =
        listOf(creatorId, paidById, otherId).map { userId ->
            equalSplit(userId, (10.0 / 3).toString())
        }

    private fun equalSplit(
        participantId: UUID,
        resolvedAmount: String,
    ) = TabEntrySplit(
        id = UUID.randomUUID(),
        participantId = participantId,
        participant = null,
        split = Split.Equal,
        resolvedAmount = BigDecimal(resolvedAmount),
    )

    private fun exactSplit(
        participantId: UUID,
        amount: String,
    ) = TabEntrySplit(
        id = UUID.randomUUID(),
        participantId = participantId,
        participant = null,
        split = Split.ExactAmount(BigDecimal(amount)),
        resolvedAmount = BigDecimal(amount),
    )

    init {
        // mockk relaxes the erased JpaRepository.save to Object; the Kotlin call site expects the
        // entity type, so it needs a real answer even though the return value is unused.
        every { tabEntryHistoryRepository.save(any()) } answers { firstArg() }
    }

    private fun arrangeUpdate(entry: TabEntryEntity) {
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupParticipantRepository.findById(any()) } answers {
            Optional.ofNullable(listOf(creator, paidBy, other).firstOrNull { it.userId == firstArg() })
        }
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { tabEntryRepository.save(any()) } answers { assignSplitIds(firstArg()) }
    }

    // Hibernate assigns split ids during the flush inside save(); the mock has to do the same or
    // the service's own DTO mapping trips over a null id.
    private fun assignSplitIds(entry: TabEntryEntity) =
        entry.apply { splits.forEach { split -> if (split.id == null) split.id = UUID.randomUUID() } }

    private fun capturedChanges(): List<GroupActivityService.ActivityChange> {
        val changes = slot<List<GroupActivityService.ActivityChange>>()
        verify {
            groupActivityService.record(
                groupId = any(),
                actorUserId = any(),
                type = ActivityType.ENTRY_UPDATED,
                tabEntryId = any(),
                entryType = any(),
                entryTitle = any(),
                amount = any(),
                currency = any(),
                targetUserId = any(),
                targetUsername = any(),
                entryVersion = any(),
                changes = capture(changes),
            )
        }
        return changes.captured
    }

    private fun List<GroupActivityService.ActivityChange>.field(field: ActivityChangeField) =
        singleOrNull { it.field == field }

    @Test
    fun `a title and amount edit reports the values from before the edit`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "new title",
            amount = BigDecimal("25.00"),
            splits = listOf(exactSplit(paidById, "25.00")),
        )

        val changes = capturedChanges()
        assertEquals("old title", changes.field(ActivityChangeField.TITLE)?.oldValue)
        assertEquals("new title", changes.field(ActivityChangeField.TITLE)?.newValue)
        assertEquals("10.00", changes.field(ActivityChangeField.AMOUNT)?.oldValue)
        assertEquals("25.00", changes.field(ActivityChangeField.AMOUNT)?.newValue)
    }

    @Test
    fun `untouched fields produce no change rows`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "new title",
            splits = listOf(exactSplit(paidById, "10.00")),
        )

        val changes = capturedChanges()
        assertEquals(listOf(ActivityChangeField.TITLE), changes.map { it.field })
    }

    @Test
    fun `a re-sent identical edit produces no change rows at all`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        // An offline client replaying its outbox re-sends the entry unchanged. The feed records
        // what changed, so this must not manufacture an "edited" row.
        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "old title",
            description = "old desc",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryDate = entryDate,
            paidByUserId = paidById,
            splits = listOf(exactSplit(paidById, "10.00")),
        )

        assertTrue(capturedChanges().isEmpty())
    }

    @Test
    fun `an amount resent at a different scale is not a change`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        // BigDecimal("10.00") != BigDecimal("10.0000") by equals, but nothing changed for the user
        // and "10.00 -> 10.0000" would be a nonsense row in the feed.
        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            amount = BigDecimal("10.0000"),
            splits = listOf(exactSplit(paidById, "10.0000")),
        )

        assertNull(capturedChanges().field(ActivityChangeField.AMOUNT))
    }

    @Test
    fun `paidBy is reported as a raw user id, never a username`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            paidByUserId = otherId,
            splits = listOf(exactSplit(paidById, "10.00")),
        )

        val paidByChange = capturedChanges().field(ActivityChangeField.PAID_BY)
        assertEquals(paidById.toString(), paidByChange?.oldValue)
        assertEquals(otherId.toString(), paidByChange?.newValue)
    }

    @Test
    fun `a changed split distribution is a flag with no per-participant detail`() {
        val entry = expenseEntity()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            splits = listOf(exactSplit(paidById, "6.00"), exactSplit(otherId, "4.00")),
        )

        val splitsChange = capturedChanges().field(ActivityChangeField.SPLITS)
        assertEquals(ActivityChangeField.SPLITS, splitsChange?.field)
        assertNull(splitsChange?.oldValue)
        assertNull(splitsChange?.newValue)
    }

    /**
     * The stored side is read back from a `NUMERIC(19,4)` column while the incoming side still holds
     * the client's raw `Double` share, so an equal split of a total that does not divide cleanly used
     * to compare as a different distribution — flagging SPLITS on every edit of an untouched split.
     */
    @Test
    fun `re-sending an unevenly divisible equal split at full precision is not a split change`() {
        val entry = expenseEntityWithEqualSplits()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            title = "new title",
            splits = unroundedEqualSplits(),
        )

        assertNull(capturedChanges().field(ActivityChangeField.SPLITS))
        assertNotNull(capturedChanges().field(ActivityChangeField.TITLE))
    }

    /**
     * Equal shares move whenever the total does, so keying the diff on them made every amount edit
     * claim the split changed too — next to an AMOUNT row already saying exactly that.
     */
    @Test
    fun `changing only the amount of an equally split entry does not flag the split`() {
        val entry = expenseEntityWithEqualSplits()
        arrangeUpdate(entry)

        service.updateExpense(
            tabEntryId = entryId,
            modifiedByUserId = creatorId,
            amount = BigDecimal("20.00"),
            splits =
                listOf(
                    equalSplit(creatorId, "6.666666666666667"),
                    equalSplit(paidById, "6.666666666666667"),
                    equalSplit(otherId, "6.666666666666667"),
                ),
        )

        assertNull(capturedChanges().field(ActivityChangeField.SPLITS))
        assertNotNull(capturedChanges().field(ActivityChangeField.AMOUNT))
    }

    @Test
    fun `creating an entry records ENTRY_CREATED with no diff`() {
        val entry = expenseEntity()
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { groupParticipantRepository.findById(any()) } answers {
            Optional.ofNullable(listOf(creator, paidBy, other).firstOrNull { it.userId == firstArg() })
        }
        every { tabEntryRepository.findById(any()) } returns Optional.of(entry)

        service.addExpense(
            groupId = groupId,
            creatorId = creatorId,
            paidByUserId = paidById,
            title = "t",
            description = "d",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryDate = entryDate,
            splits = listOf(exactSplit(paidById, "10.00")),
            tabEntryId = null,
        )

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = creatorId,
                type = ActivityType.ENTRY_CREATED,
                tabEntryId = entryId,
                entryType = EntryTypeDatabase.EXPENSE,
                entryTitle = any(),
                amount = any(),
                currency = "EUR",
                targetUserId = null,
                targetUsername = null,
                entryVersion = any(),
                changes = emptyList(),
            )
        }
    }

    @Test
    fun `deleting an entry records ENTRY_DELETED`() {
        val entry = expenseEntity()
        every { tabEntryRepository.findById(entryId) } returns Optional.of(entry)
        every { groupRepository.findGroupById(groupId, creatorId) } returns group()
        every { groupParticipantRepository.findById(creatorId) } returns Optional.of(creator)
        every { tabEntryRepository.save(any()) } answers { firstArg() }

        service.deleteTabEntry(tabEntryId = entryId, deletedByUserId = creatorId)

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = creatorId,
                type = ActivityType.ENTRY_DELETED,
                tabEntryId = entryId,
                entryType = any(),
                // Snapshotted at delete time so "Ann deleted 'old title'" survives the entry itself.
                entryTitle = "old title",
                amount = any(),
                currency = any(),
                targetUserId = null,
                targetUsername = null,
                entryVersion = any(),
                changes = emptyList(),
            )
        }
        assertTrue(entry.isDeleted)
        assertEquals(Instant::class, entry.deletedAt!!::class)
    }
}
