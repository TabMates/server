package de.tabmates.server.groups.service

import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupMembershipHistoryEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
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
import org.springframework.context.ApplicationEventPublisher
import java.time.Instant
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which group lifecycle moments end up in the activity feed, and with which actor. Membership rows
 * name a target that is not always the actor (someone invited rather than self-joined), and the
 * group-deletion branch must stay silent — the group and its activity are about to be cascaded away.
 */
class GroupActivityWriteSiteTest {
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

    private fun group(
        participants: Set<GroupParticipantEntity>,
        title: String = "g",
        description: String? = "d",
        currency: String = "EUR",
    ) = GroupEntity(
        id = groupId,
        title = title,
        description = description,
        defaultCurrency = Currency.getInstance(currency),
        creator = participant(requesterId),
        participants = participants,
        inviteToken = "tok",
        updatedAt = Instant.EPOCH,
    )

    @Test
    fun `creating a group records GROUP_CREATED with the creator as actor`() {
        val creator = participant(requesterId)
        every { groupParticipantRepository.findByUserIdIn(any()) } returns emptySet()
        every { groupParticipantRepository.findById(requesterId) } returns Optional.of(creator)
        every { groupRepository.save(any()) } answers { (firstArg() as GroupEntity).apply { id = groupId } }

        service.createGroup(
            title = "g",
            description = "d",
            defaultCurrencyCode = "EUR",
            creatorId = requesterId,
            participantsUserIds = emptySet(),
        )

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = requesterId,
                type = ActivityType.GROUP_CREATED,
            )
        }
    }

    @Test
    fun `updating group metadata records only the fields that actually changed`() {
        val requester = participant(requesterId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester)))
        every { groupRepository.save(any()) } answers { firstArg() }
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()

        val changes = slot<List<GroupActivityService.ActivityChange>>()
        every {
            groupActivityService.record(
                groupId = any(),
                actorUserId = any(),
                type = ActivityType.GROUP_UPDATED,
                changes = capture(changes),
            )
        } returns Unit

        // Title and currency change; the description is re-sent unchanged.
        service.updateGroup(
            title = "renamed",
            description = "d",
            defaultCurrencyCode = "USD",
            groupId = groupId,
            requestedUserId = requesterId,
        )

        assertEquals(
            setOf(ActivityChangeField.TITLE, ActivityChangeField.DEFAULT_CURRENCY),
            changes.captured.map { it.field }.toSet(),
        )
        val title = changes.captured.single { it.field == ActivityChangeField.TITLE }
        assertEquals("g", title.oldValue)
        assertEquals("renamed", title.newValue)
    }

    @Test
    fun `a metadata save that changes nothing records no activity`() {
        val requester = participant(requesterId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester)))
        every { groupRepository.save(any()) } answers { firstArg() }
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()

        service.updateGroup(
            title = "g",
            description = "d",
            defaultCurrencyCode = "EUR",
            groupId = groupId,
            requestedUserId = requesterId,
        )

        verify(exactly = 0) {
            groupActivityService.record(
                groupId = any(),
                actorUserId = any(),
                type = ActivityType.GROUP_UPDATED,
                changes = any(),
            )
        }
    }

    @Test
    fun `adding a participant records MEMBER_JOINED with the inviter as actor`() {
        val requester = participant(requesterId)
        val added = participant(newUserId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester)))
        every { groupParticipantRepository.findById(requesterId) } returns Optional.of(requester)
        every { groupParticipantRepository.findById(newUserId) } returns Optional.of(added)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()
        every { groupRepository.save(any()) } answers { firstArg() }

        service.addParticipantsToGroup(
            requestedUserId = requesterId,
            groupId = groupId,
            userIds = setOf(newUserId),
        )

        // Actor is the inviter, target is the person who gained membership — they differ here.
        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = requesterId,
                type = ActivityType.MEMBER_JOINED,
                targetUserId = newUserId,
                targetUsername = added.username,
            )
        }
    }

    @Test
    fun `joining with an invite token makes the joiner their own actor`() {
        val existing = participant(requesterId)
        val joiner = participant(newUserId)
        every { groupRepository.findByInviteToken("tok") } returns Optional.of(group(setOf(existing))).get()
        every { groupParticipantRepository.findById(newUserId) } returns Optional.of(joiner)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()
        every { groupRepository.save(any()) } answers { firstArg() }

        service.joinGroupWithInviteToken(token = "tok", requestedUserId = newUserId)

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = newUserId,
                type = ActivityType.MEMBER_JOINED,
                targetUserId = newUserId,
                targetUsername = joiner.username,
            )
        }
    }

    @Test
    fun `leaving records MEMBER_LEFT and a membership history row`() {
        val requester = participant(requesterId)
        val other = participant(otherId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester, other)))
        every { groupRepository.save(any()) } answers { firstArg() }

        service.removeParticipantFromGroup(groupId = groupId, userId = otherId)

        verify(exactly = 1) {
            groupActivityService.record(
                groupId = groupId,
                actorUserId = otherId,
                type = ActivityType.MEMBER_LEFT,
                targetUserId = otherId,
                targetUsername = other.username,
            )
        }

        val history = slot<GroupMembershipHistoryEntity>()
        verify(exactly = 1) { groupMembershipHistoryRepository.save(capture(history)) }
        assertEquals(MembershipChangeType.LEFT, history.captured.changeType)
        assertEquals(otherId, history.captured.userId)
        assertEquals(otherId, history.captured.performedByUserId)
    }

    @Test
    fun `the leave path never emits MEMBER_REMOVED, even during account deletion`() {
        // removeParticipantFromGroup covers only departures the member brought on themselves, so
        // actor and target are the same person and MEMBER_LEFT is the honest description. Removal
        // by someone else lives in removeParticipant — see GroupRemoveParticipantTest.
        val requester = participant(requesterId)
        val other = participant(otherId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester, other)))
        every { groupRepository.save(any()) } answers { firstArg() }

        service.removeParticipantFromGroup(groupId = groupId, userId = otherId)
        service.removeUserFromAllGroups(otherId)

        verify(exactly = 0) {
            groupActivityService.record(
                groupId = any(),
                actorUserId = any(),
                type = ActivityType.MEMBER_REMOVED,
                targetUserId = any(),
                targetUsername = any(),
            )
        }
        verify(exactly = 0) {
            groupMembershipHistoryRepository.save(
                match { it.changeType == MembershipChangeType.REMOVED },
            )
        }
    }

    @Test
    fun `the last member leaving writes no activity because the group is being deleted`() {
        val requester = participant(requesterId)
        val placeholder =
            GroupParticipantEntity(
                userId = UUID.randomUUID(),
                username = "ghost",
                email = null,
                userType = UserTypeDatabase.PLACEHOLDER,
            )
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester, placeholder)))
        every { groupParticipantRepository.findCleanupCandidateIdsForGroup(groupId) } returns emptyList()

        service.removeParticipantFromGroup(groupId = groupId, userId = requesterId)

        // Everything this group owns, activity included, is about to cascade away.
        verify(exactly = 0) {
            groupActivityService.record(
                groupId = any(),
                actorUserId = any(),
                type = any(),
                targetUserId = any(),
                targetUsername = any(),
            )
        }
        verify(exactly = 0) { groupMembershipHistoryRepository.save(any()) }
    }

    @Test
    fun `deleting a group needs no explicit activity cleanup`() {
        // The Trap-1 payoff: group_activity cascades from groups and holds no FK to
        // group_participants, so unlike tab_entry_history it neither needs a manual delete nor can
        // block the participant cleanup that follows.
        val requester = participant(requesterId)
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(requester)))
        every { groupParticipantRepository.findCleanupCandidateIdsForGroup(groupId) } returns emptyList()

        service.removeParticipantFromGroup(groupId = groupId, userId = requesterId)

        verify(exactly = 1) { tabEntryHistoryRepository.deleteByGroupId(groupId) }
        verify { groupRepository.delete(any()) }
        assertTrue(true)
    }
}
