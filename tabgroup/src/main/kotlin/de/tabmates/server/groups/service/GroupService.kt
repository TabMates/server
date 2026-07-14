package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.common.domain.exception.ForbiddenException
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.infra.security.TokenGenerator
import de.tabmates.server.groups.api.dto.GroupInvitePreviewDto
import de.tabmates.server.groups.api.dto.TabEntryDto
import de.tabmates.server.groups.api.mappers.toGroupParticipantDto
import de.tabmates.server.groups.api.mappers.toTabEntryDto
import de.tabmates.server.groups.domain.event.GroupCreatedEvent
import de.tabmates.server.groups.domain.event.GroupDeletedEvent
import de.tabmates.server.groups.domain.event.GroupMetadataChangedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantJoinedEvent
import de.tabmates.server.groups.domain.event.GroupParticipantLeftEvent
import de.tabmates.server.groups.domain.event.PlaceholderClaimedEvent
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidInviteTokenException
import de.tabmates.server.groups.domain.model.Group
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.mappers.toGroup
import de.tabmates.server.groups.infra.database.mappers.toTabEntry
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.Currency
import java.util.UUID

@Service
class GroupService(
    private val groupRepository: GroupRepository,
    private val groupParticipantRepository: GroupParticipantRepository,
    private val tabEntryRepository: TabEntryRepository,
    private val tabEntryHistoryRepository: TabEntryHistoryRepository,
    private val placeholderClaimService: PlaceholderClaimService,
    private val applicationEventPublisher: ApplicationEventPublisher,
    private val eventPublisher: EventPublisher,
) {
    // Same reasoning as findGroupsByUser: keep the lazy mapping inside a session rather than
    // relying on Open-Session-In-View.
    @Transactional(readOnly = true)
    fun getGroupById(
        groupId: GroupId,
        requestedUserId: UserId,
    ): Group? {
        return groupRepository
            .findGroupById(groupId, requestedUserId)
            ?.toGroup(lastTabEntryForGroup(groupId))
    }

    // readOnly transaction so lazy associations (e.g. a tab entry's split participants) can be
    // initialised during mapping. Without it this only works under Open-Session-In-View, which
    // does not cover the WebSocket connection path (afterConnectionEstablished) and there throws
    // LazyInitializationException, closing the socket and preventing any queued write from syncing.
    @Transactional(readOnly = true)
    fun findGroupsByUser(userId: UserId): List<Group> {
        val groupEntities = groupRepository.findAllByUserId(userId)
        val groupIds = groupEntities.mapNotNull { it.id }
        val latestTabEntries =
            tabEntryRepository
                .findLatestTabEntryByGroupIds(groupIds.toSet())
                .associateBy { it.groupId }

        return groupEntities
            .map { it.toGroup(lastTabEntry = latestTabEntries[it.id]?.toTabEntry()) }
            .sortedByDescending { it.lastActivityAt }
    }

    @Transactional
    fun createGroup(
        title: String,
        description: String?,
        defaultCurrencyCode: String,
        creatorId: UserId,
        participantsUserIds: Set<UserId>,
    ): Group {
        val otherParticipants = groupParticipantRepository.findByUserIdIn(participantsUserIds)

        val creator =
            groupParticipantRepository.findByIdOrNull(creatorId)
                ?: throw GroupParticipantNotFoundException(creatorId)

        return groupRepository
            .save(
                GroupEntity(
                    title = title,
                    description = description,
                    defaultCurrency = Currency.getInstance(defaultCurrencyCode),
                    creator = creator,
                    participants = setOf(creator) + otherParticipants,
                    inviteToken = TokenGenerator.generateSecureToken(),
                ),
            ).toGroup(lastTabEntry = null)
            .also { entity ->
                applicationEventPublisher.publishEvent(
                    GroupCreatedEvent(
                        groupId = entity.id,
                        participantIds = entity.participants.map { it.userId }.toSet(),
                    ),
                )
            }
    }

    @Transactional
    fun updateGroup(
        title: String,
        description: String?,
        defaultCurrencyCode: String,
        groupId: GroupId,
        requestedUserId: UserId,
    ): Group {
        val group =
            groupRepository.findByIdOrNull(groupId)
                ?: throw GroupNotFoundException()

        val isUserParticipant = group.participants.any { it.userId == requestedUserId }
        if (!isUserParticipant) {
            throw ForbiddenException()
        }

        group.title = title
        group.description = description
        group.defaultCurrency = Currency.getInstance(defaultCurrencyCode)

        val lastTabEntry = lastTabEntryForGroup(groupId)
        return groupRepository
            .save(group)
            .toGroup(lastTabEntry)
            .also {
                applicationEventPublisher.publishEvent(
                    GroupMetadataChangedEvent(groupId = groupId),
                )
            }
    }

    @Transactional
    fun addParticipantsToGroup(
        requestedUserId: UserId,
        groupId: GroupId,
        userIds: Set<UserId>,
    ): Group {
        val group =
            groupRepository.findByIdOrNull(groupId)
                ?: throw GroupNotFoundException()

        val isRequestingUserParticipantInGroup = group.participants.any { it.userId == requestedUserId }
        if (!isRequestingUserParticipantInGroup) {
            throw ForbiddenException()
        }

        return addParticipantsToGroupInternal(group, groupId, userIds, actorId = requestedUserId)
    }

    @Transactional
    fun addNewParticipantsToGroup(
        requestedUserId: UserId,
        groupId: GroupId,
        usernames: Set<String>,
    ): Group {
        val group =
            groupRepository.findByIdOrNull(groupId)
                ?: throw GroupNotFoundException()

        val isRequestingUserParticipantInGroup = group.participants.any { it.userId == requestedUserId }
        if (!isRequestingUserParticipantInGroup) {
            throw ForbiddenException()
        }

        val newUsers =
            usernames.map { username ->
                GroupParticipantEntity(
                    userId = UUID.randomUUID(),
                    username = username,
                    email = null,
                    userType = UserTypeDatabase.PLACEHOLDER,
                )
            }
        groupParticipantRepository.saveAll(newUsers)

        return addParticipantsToGroupInternal(
            group,
            groupId,
            newUsers
                .map {
                    it.userId
                }.toSet(),
            actorId = requestedUserId,
        )
    }

    @Transactional
    fun removeParticipantFromGroup(
        groupId: GroupId,
        userId: UserId,
    ) {
        val group =
            groupRepository.findByIdOrNull(groupId)
                ?: throw GroupNotFoundException()

        val participantToRemove =
            group.participants.firstOrNull { it.userId == userId }
                ?: throw GroupParticipantNotFoundException(userId)

        // A group is alive only while it still has a real member. Placeholders (and any anonymized
        // DELETED rows, which are never in the membership set) do not keep it alive: once the last
        // REGISTERED/ANONYMOUS user leaves, the group is dead and everything it owns is removed.
        val hasRemainingRealUser =
            (group.participants - participantToRemove).any {
                it.userType == UserTypeDatabase.REGISTERED || it.userType == UserTypeDatabase.ANONYMOUS
            }
        if (!hasRemainingRealUser) {
            deleteGroupAndCleanup(group)
            return
        }

        groupRepository.save(
            group.apply {
                this.participants = group.participants - participantToRemove
                // See addParticipantsToGroupInternal: bump the change cursor explicitly so a
                // remaining member's delta sync picks up the membership change.
                this.updatedAt = Instant.now()
            },
        )

        applicationEventPublisher.publishEvent(
            GroupParticipantLeftEvent(
                groupId = groupId,
                userId = userId,
            ),
        )
    }

    /**
     * Deletes a group whose last real member just left, along with everything it owns and any now
     * orphaned participant rows. Deleting the group row cascades tab entries, splits, membership
     * history and membership rows (DB-level ON DELETE CASCADE); tab-entry history has no such
     * cascade and is removed explicitly. Afterwards each placeholder / anonymized DELETED user
     * that lived in this group is deleted, but only if no other group still references it (a
     * DELETED user may have data in several groups) — leaving no stale rows behind.
     */
    private fun deleteGroupAndCleanup(group: GroupEntity) {
        val groupId = group.id!!

        val cleanupCandidates = groupParticipantRepository.findCleanupCandidateIdsForGroup(groupId)

        tabEntryHistoryRepository.deleteByGroupId(groupId)
        groupRepository.delete(group)
        // Force the group delete (and its DB cascades) to run before the reference checks below,
        // otherwise the candidates would still look referenced by their own about-to-be-deleted data.
        groupRepository.flush()

        cleanupCandidates.forEach { candidateId ->
            if (!groupParticipantRepository.isReferencedByAnyGroupData(candidateId)) {
                groupParticipantRepository.deleteById(candidateId)
            }
        }

        applicationEventPublisher.publishEvent(
            GroupDeletedEvent(
                groupId = groupId,
            ),
        )
    }

    // Account deletion: drop the user from every group they still belong to, reusing the same
    // leave semantics (empty groups are deleted, remaining members get notified). Idempotent on
    // RabbitMQ redelivery because findAllByUserId no longer returns groups already left.
    @Transactional
    fun removeUserFromAllGroups(userId: UserId) {
        groupRepository.findAllByUserId(userId).forEach { group ->
            val groupId = group.id ?: return@forEach
            removeParticipantFromGroup(groupId, userId)
        }
    }

    @Transactional
    fun rotateGroupInviteToken(
        groupId: GroupId,
        requestedUserId: UserId,
    ): Group {
        val group =
            groupRepository.findByIdOrNull(groupId)
                ?: throw GroupNotFoundException()

        val isUserParticipant = group.participants.any { it.userId == requestedUserId }
        if (!isUserParticipant) {
            throw ForbiddenException()
        }

        group.inviteToken = TokenGenerator.generateSecureToken()
        return groupRepository
            .save(group)
            .toGroup(lastTabEntryForGroup(groupId))
    }

    @Transactional
    fun joinGroupWithInviteToken(
        token: String,
        requestedUserId: UserId,
        claimPlaceholderUserId: UserId? = null,
    ): Group {
        val group =
            groupRepository.findByInviteToken(token)
                ?: throw InvalidInviteTokenException()

        val alreadyParticipant = group.participants.any { it.userId == requestedUserId }
        if (alreadyParticipant) {
            return group.toGroup(lastTabEntryForGroup(group.id!!))
        }

        if (claimPlaceholderUserId != null) {
            placeholderClaimService.reassignAndDeletePlaceholder(
                group = group,
                placeholderUserId = claimPlaceholderUserId,
                claimerUserId = requestedUserId,
            )
        }

        val updatedGroup =
            addParticipantsToGroupInternal(group, group.id!!, setOf(requestedUserId), actorId = requestedUserId)

        if (claimPlaceholderUserId != null) {
            applicationEventPublisher.publishEvent(
                PlaceholderClaimedEvent(
                    groupId = group.id!!,
                    claimerUserId = requestedUserId,
                    placeholderUserId = claimPlaceholderUserId,
                ),
            )
        }

        return updatedGroup
    }

    @Transactional(readOnly = true)
    fun getGroupInvitePreview(token: String): GroupInvitePreviewDto {
        val group =
            groupRepository.findByInviteToken(token)
                ?: throw InvalidInviteTokenException()

        val domainGroup = group.toGroup()
        val placeholders =
            domainGroup.participants
                .filter { it.userType == UserType.PLACEHOLDER }
                .map { it.toGroupParticipantDto() }

        return GroupInvitePreviewDto(
            groupName = domainGroup.title,
            creatorUsername = domainGroup.creator.username,
            memberCount = domainGroup.participants.size,
            claimablePlaceholders = placeholders,
        )
    }

    @Cacheable(
        value = ["tabEntries"],
        key = "#groupId",
        condition = "#beforeDate == null && #pageSize <= 50",
        sync = true,
    )
    fun getTabEntries(
        groupId: GroupId,
        beforeDate: LocalDate?,
        beforeCreatedAt: Instant?,
        pageSize: Int,
    ): List<TabEntryDto> {
        val page = PageRequest.of(0, pageSize)
        val slice =
            if (beforeDate != null && beforeCreatedAt != null) {
                tabEntryRepository.findByGroupIdBeforeEntryDate(
                    groupId = groupId,
                    beforeDate = beforeDate,
                    beforeCreatedAt = beforeCreatedAt,
                    pageable = page,
                )
            } else {
                tabEntryRepository.findFirstPageByGroupId(groupId, page)
            }
        return slice.content.map { it.toTabEntry().toTabEntryDto() }
    }

    private fun addParticipantsToGroupInternal(
        group: GroupEntity,
        groupId: GroupId,
        userIds: Set<UserId>,
        actorId: UserId,
    ): Group {
        val users =
            userIds.map { userId ->
                groupParticipantRepository.findByIdOrNull(userId)
                    ?: throw GroupParticipantNotFoundException(userId)
            }

        // Snapshot before the mutation below: the members who should be told about the join.
        // In the self-join case this naturally excludes the joiner.
        val preAddParticipantIds = group.participants.map { it.userId }.toSet()
        val actor =
            users.firstOrNull { it.userId == actorId }
                ?: groupParticipantRepository.findByIdOrNull(actorId)
                ?: throw GroupParticipantNotFoundException(actorId)

        val lastTabEntry = lastTabEntryForGroup(groupId)
        val updatedGroup =
            groupRepository
                .save(
                    group.apply {
                        this.participants = group.participants + users
                        // Collection-only changes don't reliably trip @UpdateTimestamp, so bump the
                        // group's change cursor explicitly to make this catchable by delta sync.
                        this.updatedAt = Instant.now()
                    },
                ).toGroup(lastTabEntry)

        applicationEventPublisher.publishEvent(
            GroupParticipantJoinedEvent(
                groupId = groupId,
                userIds = userIds,
            ),
        )
        eventPublisher.publish(
            event =
                TabGroupEvent.ParticipantsJoined(
                    groupId = groupId,
                    groupName = group.title,
                    actorId = actorId,
                    actorUsername = actor.username,
                    joinedUserIds = userIds,
                    joinedUsernames = users.map { it.username },
                    recipientUserIds = preAddParticipantIds,
                ),
        )

        return updatedGroup
    }

    private fun lastTabEntryForGroup(groupId: GroupId): TabEntry? {
        return tabEntryRepository
            .findLatestTabEntryByGroupIds(setOf(groupId))
            .firstOrNull()
            ?.toTabEntry()
    }
}
