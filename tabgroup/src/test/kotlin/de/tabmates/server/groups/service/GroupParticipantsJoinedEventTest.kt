package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.infra.messagequeue.EventPublisher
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
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.util.Currency
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * ParticipantsJoined drives the "someone joined your group" push notification. The recipient set
 * must be the pre-join membership snapshot: existing members get notified, the joiner does not.
 */
class GroupParticipantsJoinedEventTest {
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
    private val memberId = UUID.randomUUID()
    private val joinerId = UUID.randomUUID()

    private fun participant(
        userId: UUID,
        username: String,
    ) = GroupParticipantEntity(
        userId = userId,
        username = username,
        email = "$userId@x.test",
        userType = UserTypeDatabase.REGISTERED,
    )

    private val member = participant(memberId, "member")
    private val joiner = participant(joinerId, "joiner")

    private fun group(participants: Set<GroupParticipantEntity>) =
        GroupEntity(
            id = groupId,
            title = "Rome Trip",
            defaultCurrency = Currency.getInstance("EUR"),
            creator = member,
            participants = participants,
            inviteToken = "tok",
        )

    @Test
    fun `joining via invite token notifies only the pre-join members`() {
        every { groupRepository.findByInviteToken("tok") } returns group(setOf(member))
        every { groupParticipantRepository.findById(joinerId) } returns Optional.of(joiner)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()
        every { groupRepository.save(any()) } answers { firstArg() }
        val published = slot<TabGroupEvent>()
        every { eventPublisher.publish(capture(published)) } returns true

        service.joinGroupWithInviteToken(token = "tok", requestedUserId = joinerId)

        val event = assertIs<TabGroupEvent.ParticipantsJoined>(published.captured)
        assertEquals(setOf(memberId), event.recipientUserIds)
        assertEquals(setOf(joinerId), event.joinedUserIds)
        assertEquals(listOf("joiner"), event.joinedUsernames)
        assertEquals(joinerId, event.actorId)
        assertEquals("joiner", event.actorUsername)
        assertEquals("Rome Trip", event.groupName)
    }

    @Test
    fun `adding a participant as an existing member marks that member as the actor`() {
        every { groupRepository.findById(groupId) } returns Optional.of(group(setOf(member)))
        every { groupParticipantRepository.findById(memberId) } returns Optional.of(member)
        every { groupParticipantRepository.findById(joinerId) } returns Optional.of(joiner)
        every { tabEntryRepository.findLatestTabEntryByGroupIds(any()) } returns emptyList()
        every { groupRepository.save(any()) } answers { firstArg() }
        val published = slot<TabGroupEvent>()
        every { eventPublisher.publish(capture(published)) } returns true

        service.addParticipantsToGroup(
            requestedUserId = memberId,
            groupId = groupId,
            userIds = setOf(joinerId),
        )

        val event = assertIs<TabGroupEvent.ParticipantsJoined>(published.captured)
        assertEquals(memberId, event.actorId)
        assertEquals("member", event.actorUsername)
        assertEquals(setOf(memberId), event.recipientUserIds)
        assertEquals(setOf(joinerId), event.joinedUserIds)
    }
}
