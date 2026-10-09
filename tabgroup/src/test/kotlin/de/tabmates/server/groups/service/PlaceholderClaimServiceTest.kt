package de.tabmates.server.groups.service

import de.tabmates.server.groups.domain.exception.ParticipantIsNotPlaceholderException
import de.tabmates.server.groups.domain.exception.PlaceholderNotFoundException
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.TabEntryHistoryEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ChangeTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupActivityRepository
import de.tabmates.server.groups.infra.database.repositories.GroupMembershipHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringTemplateSplitRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import de.tabmates.server.groups.infra.snapshot.SplitSnapshotData
import de.tabmates.server.groups.infra.snapshot.SplitsSnapshotCodec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaceholderClaimServiceTest {
    private val groupParticipantRepository = mockk<GroupParticipantRepository>(relaxed = true)
    private val tabEntryRepository = mockk<TabEntryRepository>(relaxed = true)
    private val tabEntrySplitRepository = mockk<TabEntrySplitRepository>(relaxed = true)
    private val tabEntryHistoryRepository = mockk<TabEntryHistoryRepository>(relaxed = true)
    private val groupActivityRepository = mockk<GroupActivityRepository>(relaxed = true)
    private val groupMembershipHistoryRepository = mockk<GroupMembershipHistoryRepository>(relaxed = true)
    private val recurringSeriesRepository = mockk<RecurringSeriesRepository>(relaxed = true)
    private val recurringRuleRepository = mockk<RecurringRuleRepository>(relaxed = true)
    private val recurringTemplateSplitRepository = mockk<RecurringTemplateSplitRepository>(relaxed = true)
    private val recurringExceptionRepository = mockk<RecurringExceptionRepository>(relaxed = true)

    private val service =
        PlaceholderClaimService(
            groupParticipantRepository = groupParticipantRepository,
            tabEntryRepository = tabEntryRepository,
            tabEntrySplitRepository = tabEntrySplitRepository,
            tabEntryHistoryRepository = tabEntryHistoryRepository,
            groupActivityRepository = groupActivityRepository,
            groupMembershipHistoryRepository = groupMembershipHistoryRepository,
            recurringSeriesRepository = recurringSeriesRepository,
            recurringRuleRepository = recurringRuleRepository,
            recurringTemplateSplitRepository = recurringTemplateSplitRepository,
            recurringExceptionRepository = recurringExceptionRepository,
        )

    private val placeholderId = UUID.randomUUID()
    private val claimerId = UUID.randomUUID()
    private val creatorId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()

    private fun participant(
        userId: UUID,
        type: UserTypeDatabase,
        username: String = "u-$userId",
    ) = GroupParticipantEntity(
        userId = userId,
        username = username,
        email = if (type == UserTypeDatabase.REGISTERED) "$userId@x.test" else null,
        userType = type,
    )

    private fun group(
        placeholderInGroup: Boolean = true,
        placeholder: GroupParticipantEntity = participant(placeholderId, UserTypeDatabase.PLACEHOLDER),
    ): GroupEntity {
        val creator = participant(creatorId, UserTypeDatabase.REGISTERED, "creator")
        val participants =
            if (placeholderInGroup) setOf(creator, placeholder) else setOf(creator)
        return GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = creator,
            participants = participants,
            inviteToken = "tok",
        )
    }

    @Test
    fun `happy path reassigns all references scoped to group and deletes placeholder`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder
        every { tabEntryHistoryRepository.findBySplitsSnapshotContaining(any(), any()) } returns emptyList()

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        verify(exactly = 1) { tabEntryRepository.reassignAllUserReferences(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { tabEntrySplitRepository.reassignParticipant(groupId, placeholderId, claimerId) }
        verify(
            exactly = 1,
        ) { tabEntryHistoryRepository.reassignAllUserReferences(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { groupParticipantRepository.delete(placeholder) }

        assertTrue(grp.participants.none { it.userId == placeholderId })
    }

    @Test
    fun `recurring schedules are remapped before the placeholder is deleted`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder
        every { tabEntryHistoryRepository.findBySplitsSnapshotContaining(any(), any()) } returns emptyList()

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        // Every one of these columns is a foreign key. Miss any of them and claiming a placeholder
        // that a schedule pays, pays out to, or splits between fails the delete outright — and a
        // schedule that somehow survived would keep generating entries against an unresolvable id.
        // Ordered, because that is the half of this the column list alone does not pin down: all
        // four have to land before the participant row goes.
        verifyOrder {
            recurringRuleRepository.reassignAllUserReferences(groupId, placeholderId, claimerId)
            recurringTemplateSplitRepository.reassignParticipant(groupId, placeholderId, claimerId)
            recurringSeriesRepository.reassignCreator(groupId, placeholderId, claimerId)
            recurringExceptionRepository.reassignCreator(groupId, placeholderId, claimerId)
            groupParticipantRepository.delete(placeholder)
        }
        verify(
            exactly = 1,
        ) { recurringRuleRepository.reassignAllUserReferences(groupId, placeholderId, claimerId) }
        verify(
            exactly = 1,
        ) { recurringTemplateSplitRepository.reassignParticipant(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { recurringSeriesRepository.reassignCreator(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { recurringExceptionRepository.reassignCreator(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { groupParticipantRepository.delete(placeholder) }
    }

    /**
     * Only `recurring_series.updated_at` is the delta-sync cursor for a schedule, and three of the
     * four remaps above write child rows that never dirty it. Without the bump a client that syncs
     * with a `since` keeps the template it already had — still naming the participant id this claim
     * just deleted, which no lookup on that client will ever resolve again.
     */
    @Test
    fun `remapping a schedule moves the delta-sync cursor so clients see the new participant`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder
        every { tabEntryHistoryRepository.findBySplitsSnapshotContaining(any(), any()) } returns emptyList()
        every {
            recurringTemplateSplitRepository.reassignParticipant(groupId, placeholderId, claimerId)
        } returns 1

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        verifyOrder {
            recurringTemplateSplitRepository.reassignParticipant(groupId, placeholderId, claimerId)
            recurringSeriesRepository.touchAllByGroupId(groupId, any())
        }
    }

    /** A group with no schedules must not have every series' cursor moved for nothing. */
    @Test
    fun `a claim that remaps no schedule leaves the sync cursor alone`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder
        every { tabEntryHistoryRepository.findBySplitsSnapshotContaining(any(), any()) } returns emptyList()

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        verify(exactly = 0) { recurringSeriesRepository.touchAllByGroupId(any(), any()) }
    }

    @Test
    fun `activity and membership history are remapped before the placeholder is deleted`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder
        every { tabEntryHistoryRepository.findBySplitsSnapshotContaining(any(), any()) } returns emptyList()

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        // Activity rows have no FK, so missing this would not fail loudly — it would leave the feed
        // pointing at a deleted id the client can never resolve to a name.
        verify(
            exactly = 1,
        ) { groupActivityRepository.reassignAllUserReferences(groupId, placeholderId, claimerId) }
        // Membership history does have FKs on both user columns, so missing this breaks the claim
        // outright: the placeholder always has a JOINED row and the delete below would be rejected.
        verify(
            exactly = 1,
        ) { groupMembershipHistoryRepository.reassignAllUserReferences(groupId, placeholderId, claimerId) }
        verify(exactly = 1) { groupParticipantRepository.delete(placeholder) }
    }

    @Test
    fun `a rejected claim remaps nothing`() {
        val registered = participant(placeholderId, UserTypeDatabase.REGISTERED)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns registered

        assertThrows<ParticipantIsNotPlaceholderException> {
            service.reassignAndDeletePlaceholder(group(placeholder = registered), placeholderId, claimerId)
        }

        verify(exactly = 0) { groupActivityRepository.reassignAllUserReferences(any(), any(), any()) }
        verify(exactly = 0) { groupMembershipHistoryRepository.reassignAllUserReferences(any(), any(), any()) }
    }

    @Test
    fun `throws PlaceholderNotFound when participant row missing`() {
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns null

        assertThrows<PlaceholderNotFoundException> {
            service.reassignAndDeletePlaceholder(group(), placeholderId, claimerId)
        }

        verify(exactly = 0) { tabEntryRepository.reassignAllUserReferences(any(), any(), any()) }
    }

    @Test
    fun `throws ParticipantIsNotPlaceholder when participant is REGISTERED`() {
        val registered = participant(placeholderId, UserTypeDatabase.REGISTERED)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns registered

        assertThrows<ParticipantIsNotPlaceholderException> {
            service.reassignAndDeletePlaceholder(group(placeholder = registered), placeholderId, claimerId)
        }

        verify(exactly = 0) { tabEntryRepository.reassignAllUserReferences(any(), any(), any()) }
    }

    @Test
    fun `throws PlaceholderNotFound when placeholder exists but is not in this group`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder

        assertThrows<PlaceholderNotFoundException> {
            service.reassignAndDeletePlaceholder(group(placeholderInGroup = false), placeholderId, claimerId)
        }
    }

    @Test
    fun `rewriteSplitsSnapshots swaps only matching participantId in JSON`() {
        val placeholder = participant(placeholderId, UserTypeDatabase.PLACEHOLDER)
        val grp = group(placeholderInGroup = true, placeholder = placeholder)
        every { groupParticipantRepository.findByUserIdForUpdate(placeholderId) } returns placeholder

        val otherParticipantId = UUID.randomUUID().toString()
        val historyJson =
            SplitsSnapshotCodec.write(
                listOf(
                    SplitSnapshotData(
                        participantId = placeholderId.toString(),
                        splitType = "EQUAL",
                        value = BigDecimal("0"),
                        resolvedAmount = BigDecimal("10.00"),
                    ),
                    SplitSnapshotData(
                        participantId = otherParticipantId,
                        splitType = "EQUAL",
                        value = BigDecimal("0"),
                        resolvedAmount = BigDecimal("10.00"),
                    ),
                ),
            )
        val historyRow = historyEntityWithSplits(historyJson)
        every {
            tabEntryHistoryRepository.findBySplitsSnapshotContaining(groupId, placeholderId.toString())
        } returns listOf(historyRow)

        service.reassignAndDeletePlaceholder(grp, placeholderId, claimerId)

        val rewritten = SplitsSnapshotCodec.parse(historyRow.splitsSnapshot)
        assertEquals(2, rewritten.size)
        assertEquals(claimerId.toString(), rewritten[0].participantId)
        assertEquals(otherParticipantId, rewritten[1].participantId)
        assertEquals(0, BigDecimal("10.00").compareTo(rewritten[0].resolvedAmount))
    }

    private fun historyEntityWithSplits(json: String): TabEntryHistoryEntity =
        TabEntryHistoryEntity(
            tabEntryId = UUID.randomUUID(),
            groupId = groupId,
            version = 1,
            changeType = ChangeTypeDatabase.CREATED,
            changedAt = Instant.now(),
            changedByUserId = placeholderId,
            title = "t",
            description = "d",
            amount = BigDecimal("10.00"),
            currency = Currency.getInstance("EUR"),
            entryType = EntryTypeDatabase.EXPENSE,
            entryDate = LocalDate.now(),
            paidByUserId = placeholderId,
            creatorId = placeholderId,
            originalCreatedAt = Instant.now(),
            splitsSnapshot = json,
        )
}
