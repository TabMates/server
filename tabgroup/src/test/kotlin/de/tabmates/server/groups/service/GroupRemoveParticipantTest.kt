package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.exception.ForbiddenException
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.domain.event.GroupDeletedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantLeftEvent
import de.tabmates.server.groups.domain.event.GroupParticipantRemovedEvent
import de.tabmates.server.groups.domain.exception.CannotRemoveGroupCreatorException
import de.tabmates.server.groups.domain.exception.CannotRemoveSelfException
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupMembershipHistoryEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.MembershipChangeType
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
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.time.Instant
import java.util.Currency
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Removing *someone else* from a group. Distinct from `removeParticipantFromGroup`, which only
 * covers departures the member chose; the two write different activity types on purpose, and only
 * this one has anything to refuse.
 */
class GroupRemoveParticipantTest {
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
        every { groupRepository.save(any()) } answers { firstArg() }
    }

    private val groupId = UUID.randomUUID()
    private val creatorId = UUID.randomUUID()
    private val removerId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()
    private val outsiderId = UUID.randomUUID()

    private fun participant(
        userId: UUID,
        userType: UserTypeDatabase = UserTypeDatabase.REGISTERED,
    ) = GroupParticipantEntity(
        userId = userId,
        username = "u-$userId",
        email = if (userType == UserTypeDatabase.PLACEHOLDER) null else "$userId@x.test",
        userType = userType,
    )

    private fun group(
        participants: Set<GroupParticipantEntity>,
        creator: GroupParticipantEntity = participant(creatorId),
    ) = GroupEntity(
        id = groupId,
        title = "Rome Trip",
        description = "d",
        defaultCurrency = Currency.getInstance("EUR"),
        creator = creator,
        participants = participants,
        inviteToken = "tok",
        updatedAt = Instant.EPOCH,
    )

    /** Creator, remover and target — the smallest group where every rule is exercisable. */
    private fun threeMemberGroup(target: GroupParticipantEntity = participant(targetId)): GroupEntity {
        val group = group(setOf(participant(creatorId), participant(removerId), target))
        every { groupRepository.findByIdForUpdate(groupId) } returns group
        return group
    }

    @Test
    fun `the group is loaded under a write lock so concurrent departures serialize`() {
        // Two members removing the same person, or a member removing someone who is leaving right
        // then, would otherwise both pass their checks against the same membership and both act.
        threeMemberGroup()

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        verify(exactly = 1) { groupRepository.findByIdForUpdate(groupId) }
        verify(exactly = 0) { groupRepository.findById(any()) }
    }

    @Test
    fun `an unknown group is not found`() {
        every { groupRepository.findByIdForUpdate(groupId) } returns null

        assertThrows<GroupNotFoundException> {
            service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)
        }
    }

    @Test
    fun `a non-member cannot remove anyone`() {
        threeMemberGroup()

        assertThrows<ForbiddenException> {
            service.removeParticipant(groupId = groupId, removerId = outsiderId, targetUserId = targetId)
        }
    }

    @Test
    fun `a non-member cannot be removed`() {
        threeMemberGroup()

        assertThrows<GroupParticipantNotFoundException> {
            service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = outsiderId)
        }
    }

    @Test
    fun `the caller's membership is checked before the target's existence`() {
        // Otherwise the two error codes let an outsider probe who is in a group they cannot see.
        threeMemberGroup()

        assertThrows<ForbiddenException> {
            service.removeParticipant(groupId = groupId, removerId = outsiderId, targetUserId = outsiderId)
        }
    }

    @Test
    fun `removing yourself is refused in favour of the leave endpoint`() {
        threeMemberGroup()

        assertThrows<CannotRemoveSelfException> {
            service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = removerId)
        }
    }

    @Test
    fun `the creator aiming at themselves is told to leave, not that creators are unremovable`() {
        // The self rule is checked first on purpose: the creator genuinely can still leave, so
        // CANNOT_REMOVE_GROUP_CREATOR would be the misleading answer of the two.
        threeMemberGroup()

        assertThrows<CannotRemoveSelfException> {
            service.removeParticipant(groupId = groupId, removerId = creatorId, targetUserId = creatorId)
        }
    }

    @Test
    fun `the creator cannot be removed by another member`() {
        threeMemberGroup()

        assertThrows<CannotRemoveGroupCreatorException> {
            service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = creatorId)
        }
    }

    @Test
    fun `a refused removal writes nothing`() {
        threeMemberGroup()

        assertThrows<CannotRemoveGroupCreatorException> {
            service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = creatorId)
        }

        verify(exactly = 0) { groupRepository.save(any()) }
        verify(exactly = 0) { groupMembershipHistoryRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `removing a member drops their membership and bumps the change cursor`() {
        val group = threeMemberGroup()

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        assertFalse(group.participants.any { it.userId == targetId })
        assertEquals(setOf(creatorId, removerId), group.participants.map { it.userId }.toSet())
        // Replacing the collection doesn't trip @UpdateTimestamp, so delta sync depends on this.
        assertTrue(group.updatedAt.isAfter(Instant.EPOCH))
    }

    @Test
    fun `removing a member records MEMBER_REMOVED with the remover as actor`() {
        val target = participant(targetId)
        threeMemberGroup(target)

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = removerId,
                type = ActivityType.MEMBER_REMOVED,
                targetUserId = targetId,
                targetUsername = target.username,
            )
        }

        val history = slot<GroupMembershipHistoryEntity>()
        verify(exactly = 1) { groupMembershipHistoryRepository.save(capture(history)) }
        assertEquals(MembershipChangeType.REMOVED, history.captured.changeType)
        assertEquals(targetId, history.captured.userId)
        assertEquals(removerId, history.captured.performedByUserId)
    }

    @Test
    fun `the websocket event names the remover so the removed user can be told`() {
        threeMemberGroup()

        val event = slot<GroupParticipantLeftEvent>()
        every { applicationEventPublisher.publishEvent(capture(event)) } returns Unit

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        assertEquals(groupId, event.captured.groupId)
        assertEquals(targetId, event.captured.userId)
        assertEquals(removerId, event.captured.removedByUserId)
    }

    @Test
    fun `the notification payload names the remaining members, not the removed one`() {
        val target = participant(targetId)
        threeMemberGroup(target)

        val events = mutableListOf<Any>()
        every { applicationEventPublisher.publishEvent(capture(events)) } returns Unit

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        val removed = events.filterIsInstance<GroupParticipantRemovedEvent>().single()
        assertEquals(setOf(creatorId, removerId), removed.remainingParticipantIds)
        assertFalse(targetId in removed.remainingParticipantIds, "the removed user is told separately")
        assertEquals("Rome Trip", removed.groupName)
        assertEquals(removerId, removed.actorId)
        assertEquals(targetId, removed.removedUserId)
        assertEquals(target.username, removed.removedUsername)
    }

    @Test
    fun `nothing is handed to the broker while the removal can still roll back`() {
        // The relay publishes these AFTER_COMMIT; sending them here would announce a removal that
        // a later flush failure undoes.
        threeMemberGroup()

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        verify(exactly = 0) { eventPublisher.publish(any()) }
    }

    @Test
    fun `a placeholder is removed like anyone else and keeps its participant row`() {
        // Its expenses, splits and history still point at that row, so deleting it would rewrite
        // the group's past. Only a claim or the group's own death may free a placeholder id.
        val placeholder = participant(targetId, UserTypeDatabase.PLACEHOLDER)
        val group = threeMemberGroup(placeholder)

        service.removeParticipant(groupId = groupId, removerId = removerId, targetUserId = targetId)

        assertFalse(group.participants.any { it.userId == targetId })
        verify(exactly = 0) { groupParticipantRepository.delete(any()) }
        verify(exactly = 0) { groupParticipantRepository.deleteById(any()) }
        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = removerId,
                type = ActivityType.MEMBER_REMOVED,
                targetUserId = targetId,
                targetUsername = placeholder.username,
            )
        }
    }

    @Test
    fun `the last-real-member branch is unreachable, so no removal can delete a group`() {
        // The remover always survives their own call, even in the smallest possible group.
        val creator = participant(creatorId)
        val group = group(setOf(creator, participant(targetId)), creator = creator)
        every { groupRepository.findByIdForUpdate(groupId) } returns group

        service.removeParticipant(groupId = groupId, removerId = creatorId, targetUserId = targetId)

        verify(exactly = 0) { groupRepository.delete(any()) }
        verify(exactly = 0) { tabEntryHistoryRepository.deleteByGroupId(any()) }
        verify(exactly = 0) { applicationEventPublisher.publishEvent(ofType<GroupDeletedEvent>()) }
    }
}
