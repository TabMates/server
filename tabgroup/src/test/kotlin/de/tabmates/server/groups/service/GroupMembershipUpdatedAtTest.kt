package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.GroupDeletedEvent
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupMembershipHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.time.Instant
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertTrue

/**
 * Guards the delta-sync anchor for membership: adding or removing a participant only mutates the
 * join table, which does not reliably trip @UpdateTimestamp. These service methods must therefore
 * bump GroupEntity.updatedAt explicitly, otherwise a remaining member's delta sync would miss the
 * membership change.
 */
class GroupMembershipUpdatedAtTest {
    private val groupRepository = mockk<GroupRepository>(relaxed = true)
    private val groupParticipantRepository = mockk<GroupParticipantRepository>(relaxed = true)
    private val tabEntryRepository = mockk<TabEntryRepository>(relaxed = true)
    private val tabEntryHistoryRepository = mockk<TabEntryHistoryRepository>(relaxed = true)
    private val placeholderClaimService = mockk<PlaceholderClaimService>(relaxed = true)
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val eventPublisher = mockk<EventPublisher>(relaxed = true)
    private val groupActivityService = mockk<GroupActivityService>(relaxed = true)
    private val groupMembershipHistoryRepository = mockk<GroupMembershipHistoryRepository>(relaxed = true)

    private val service =
        GroupService(
            groupRepository = groupRepository,
            groupParticipantRepository = groupParticipantRepository,
            tabEntryRepository = tabEntryRepository,
            tabEntryHistoryRepository = tabEntryHistoryRepository,
            placeholderClaimService = placeholderClaimService,
            applicationEventPublisher = applicationEventPublisher,
            eventPublisher = eventPublisher,
            groupActivityService = groupActivityService,
            groupMembershipHistoryRepository = groupMembershipHistoryRepository,
        )

    init {
        // mockk relaxes the erased JpaRepository.save to Object; the Kotlin call site expects the
        // entity type, so it needs a real answer even though the return value is unused.
        every { groupMembershipHistoryRepository.save(any()) } answers { firstArg() }
    }

    private val groupId = UUID.randomUUID()
    private val requesterId = UUID.randomUUID()
    private val otherId = UUID.randomUUID()
    private val newUserId = UUID.randomUUID()

    private fun participant(userId: UUID) =
        GroupParticipantEntity(
            userId = userId,
            username = "u-$userId",
            email = "$userId@x.test",
            userType = UserTypeDatabase.REGISTERED,
        )

    // Constructed with a stale updatedAt so a real bump is observable.
    private fun group(participants: Set<GroupParticipantEntity>) =
        GroupEntity(
            id = groupId,
            title = "g",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = participant(requesterId),
            participants = participants,
            inviteToken = "tok",
            updatedAt = Instant.EPOCH,
        )

    @Test
    fun `adding a participant bumps updatedAt`() {
        val requester = participant(requesterId)
        val group = group(setOf(requester))
        val savedSlot = slot<GroupEntity>()
        every { groupRepository.findById(groupId) } returns Optional.of(group)
        every { groupParticipantRepository.findById(requesterId) } returns Optional.of(requester)
        every { groupParticipantRepository.findById(newUserId) } returns Optional.of(participant(newUserId))
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()
        every { groupRepository.save(capture(savedSlot)) } answers { firstArg() }

        service.addParticipantsToGroup(
            requestedUserId = requesterId,
            groupId = groupId,
            userIds = setOf(newUserId),
        )

        assertTrue(savedSlot.captured.updatedAt.isAfter(Instant.EPOCH))
    }

    @Test
    fun `removing a participant bumps updatedAt when the group survives`() {
        val requester = participant(requesterId)
        val other = participant(otherId)
        val group = group(setOf(requester, other))
        val savedSlot = slot<GroupEntity>()
        every { groupRepository.findById(groupId) } returns Optional.of(group)
        every { groupRepository.save(capture(savedSlot)) } answers { firstArg() }

        // Removing one of two members leaves the group alive (not the last-member delete branch).
        service.removeParticipantFromGroup(groupId = groupId, userId = otherId)

        assertTrue(savedSlot.captured.updatedAt.isAfter(Instant.EPOCH))
    }

    @Test
    fun `removing the last real user deletes the group even when a placeholder remains`() {
        val requester = participant(requesterId)
        val placeholder =
            GroupParticipantEntity(
                userId = UUID.randomUUID(),
                username = "ghost",
                email = null,
                userType = UserTypeDatabase.PLACEHOLDER,
            )
        val group = group(setOf(requester, placeholder))
        every { groupRepository.findById(groupId) } returns Optional.of(group)
        every { groupParticipantRepository.findCleanupCandidateIdsForGroup(groupId) } returns emptyList()

        // Only a placeholder would remain, so the group is dead and must be deleted, not saved.
        service.removeParticipantFromGroup(groupId = groupId, userId = requesterId)

        verify { groupRepository.delete(group) }
        verify(exactly = 0) { groupRepository.save(any()) }
        verify { applicationEventPublisher.publishEvent(ofType(GroupDeletedEvent::class)) }
    }
}
