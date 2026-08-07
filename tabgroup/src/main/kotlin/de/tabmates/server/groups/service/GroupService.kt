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
import de.tabmates.server.groups.domain.event.GroupParticipantRemovedEvent
import de.tabmates.server.groups.domain.exception.CannotRemoveGroupCreatorException
import de.tabmates.server.groups.domain.exception.CannotRemoveSelfException
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidInviteTokenException
import de.tabmates.server.groups.domain.model.Group
import de.tabmates.server.groups.domain.model.TabEntry
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.GroupMembershipHistoryEntity
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.MembershipChangeType
import de.tabmates.server.groups.infra.database.mappers.toGroup
import de.tabmates.server.groups.infra.database.mappers.toTabEntry
import de.tabmates.server.groups.infra.database.repositories.GroupMembershipHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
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
    private val groupActivityService: GroupActivityService,
    private val groupMembershipHistoryRepository: GroupMembershipHistoryRepository,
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
                // No MEMBER_JOINED rows for the founding participants: GROUP_CREATED already marks
                // the point the group (and therefore its initial membership) came into existence,
                // and a burst of joins at seq 1..n would read as if everyone was invited afterwards.
                groupActivityService.record(
                    groupId = entity.id,
                    actorUserId = creatorId,
                    type = ActivityType.GROUP_CREATED,
                )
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

        // Captured before the assignments: the entity is mutated in place, so the previous metadata
        // only exists until the first write.
        val changes =
            buildList {
                if (group.title != title) {
                    add(activityChange(ActivityChangeField.TITLE, group.title, title))
                }
                if (group.description != description) {
                    add(activityChange(ActivityChangeField.DESCRIPTION, group.description, description))
                }
                if (group.defaultCurrency.currencyCode != defaultCurrencyCode) {
                    add(
                        activityChange(
                            ActivityChangeField.DEFAULT_CURRENCY,
                            group.defaultCurrency.currencyCode,
                            defaultCurrencyCode,
                        ),
                    )
                }
            }

        group.title = title
        group.description = description
        group.defaultCurrency = Currency.getInstance(defaultCurrencyCode)

        val lastTabEntry = lastTabEntryForGroup(groupId)
        return groupRepository
            .save(group)
            .toGroup(lastTabEntry)
            .also {
                // A no-op save (client re-sent the same values) writes no activity row — the feed
                // records what changed, not what was submitted.
                if (changes.isNotEmpty()) {
                    groupActivityService.record(
                        groupId = groupId,
                        actorUserId = requestedUserId,
                        type = ActivityType.GROUP_UPDATED,
                        changes = changes,
                    )
                }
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
        // Locked: someone may be removing this same member concurrently — see findByIdForUpdate.
        val group =
            groupRepository.findByIdForUpdate(groupId)
                ?: throw GroupNotFoundException()

        val participantToRemove =
            group.participants.firstOrNull { it.userId == userId }
                ?: throw GroupParticipantNotFoundException(userId)

        if (isLastRealMember(group, participantToRemove)) {
            deleteGroupAndCleanup(group)
            return
        }

        detachParticipant(group, participantToRemove)

        // MEMBER_LEFT, never MEMBER_REMOVED: this method covers only departures a user brought on
        // themselves — self-leave (DELETE /api/group/{groupId}/leave) and removeUserFromAllGroups
        // during account deletion — so actor and target are always the same person. Being removed
        // by someone else is removeParticipant's job, and that is what writes MEMBER_REMOVED.
        recordMembershipChange(
            groupId = groupId,
            userId = userId,
            username = participantToRemove.username,
            actorId = userId,
            activityType = ActivityType.MEMBER_LEFT,
            membershipChangeType = MembershipChangeType.LEFT,
        )

        applicationEventPublisher.publishEvent(
            GroupParticipantLeftEvent(
                groupId = groupId,
                userId = userId,
            ),
        )
    }

    /**
     * Removes someone else from the group. Any member may do this to any other member or
     * placeholder; the creator alone is untouchable. Removing yourself is rejected rather than
     * silently forwarded, so `MEMBER_LEFT` keeps meaning "went of their own accord" and
     * `MEMBER_REMOVED` "was shown the door" — the two are not interchangeable in the feed.
     *
     * The removed participant's row and all of their expenses, splits and history stay exactly as
     * they are; only the membership is dropped, so the group's past still adds up. This mirrors
     * what leaving does, and applies to placeholders too.
     */
    @Transactional
    fun removeParticipant(
        groupId: GroupId,
        removerId: UserId,
        targetUserId: UserId,
    ) {
        // Locked before any rule is evaluated, so the membership these checks are made against is
        // the one that gets removed — see findByIdForUpdate. Without it two members removing the
        // same person, or a member removing someone who is leaving at that moment, both pass.
        val group =
            groupRepository.findByIdForUpdate(groupId)
                ?: throw GroupNotFoundException()

        // Membership of the caller is checked before anything is said about the target, so a
        // non-member cannot use the response to probe who is in the group.
        val remover =
            group.participants.firstOrNull { it.userId == removerId }
                ?: throw ForbiddenException()

        val participantToRemove =
            group.participants.firstOrNull { it.userId == targetUserId }
                ?: throw GroupParticipantNotFoundException(targetUserId)

        // Ordered before the creator check on purpose: a creator aiming at themselves should be
        // sent to the leave endpoint, which still works for them, rather than be told creators can
        // never be removed — which would be true of everyone else but not of them.
        if (targetUserId == removerId) {
            throw CannotRemoveSelfException()
        }
        if (targetUserId == group.creator.userId) {
            throw CannotRemoveGroupCreatorException()
        }

        // The remover holds a valid token, so they are a REGISTERED/ANONYMOUS participant, and they
        // are not the one leaving — the group therefore always keeps a real member here. Asserting
        // it means a future break of that reasoning surfaces as an error instead of quietly
        // deleting the group and everything in it behind a 200.
        check(!isLastRealMember(group, participantToRemove)) {
            "removeParticipant must never empty group $groupId: remover $removerId should remain a member"
        }

        // Read before detachParticipant mutates the set in place. These are the people still in the
        // group afterwards; the removed user hears about it through their own event below.
        val remainingParticipantIds = (group.participants - participantToRemove).map { it.userId }.toSet()

        detachParticipant(group, participantToRemove)

        recordMembershipChange(
            groupId = groupId,
            userId = targetUserId,
            username = participantToRemove.username,
            actorId = removerId,
            activityType = ActivityType.MEMBER_REMOVED,
            membershipChangeType = MembershipChangeType.REMOVED,
        )

        applicationEventPublisher.publishEvent(
            GroupParticipantLeftEvent(
                groupId = groupId,
                userId = targetUserId,
                removedByUserId = removerId,
            ),
        )

        // The broker notifications are relayed from this after the transaction commits
        // (GroupRemovalEventRelay), so nobody is told about a removal that then rolled back.
        applicationEventPublisher.publishEvent(
            GroupParticipantRemovedEvent(
                groupId = groupId,
                groupName = group.title,
                actorId = removerId,
                actorUsername = remover.username,
                removedUserId = targetUserId,
                removedUsername = participantToRemove.username,
                remainingParticipantIds = remainingParticipantIds,
            ),
        )
    }

    /**
     * A group is alive only while it still has a real member. Placeholders (and any anonymized
     * DELETED rows, which are never in the membership set) do not keep it alive: once the last
     * REGISTERED/ANONYMOUS user leaves, the group is dead and everything it owns is removed.
     */
    private fun isLastRealMember(
        group: GroupEntity,
        leaving: GroupParticipantEntity,
    ): Boolean =
        (group.participants - leaving).none {
            it.userType == UserTypeDatabase.REGISTERED || it.userType == UserTypeDatabase.ANONYMOUS
        }

    private fun detachParticipant(
        group: GroupEntity,
        participant: GroupParticipantEntity,
    ): GroupEntity =
        groupRepository.save(
            group.apply {
                this.participants = group.participants - participant
                // See addParticipantsToGroupInternal: bump the change cursor explicitly so a
                // remaining member's delta sync picks up the membership change.
                this.updatedAt = Instant.now()
            },
        )

    /**
     * Deletes a group whose last real member just left, along with everything it owns and any now
     * orphaned participant rows. Deleting the group row cascades tab entries, splits, membership
     * history, activity (and its change rows) and membership rows (DB-level ON DELETE CASCADE);
     * tab-entry history has no such cascade and is removed explicitly. `group_activity` needs no
     * line here on purpose — it holds no foreign key to `group_participants`, so unlike tab-entry
     * history it can never block the participant cleanup below. Afterwards each placeholder /
     * anonymized DELETED user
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
        groupRepository
            .findAllByUserId(userId)
            .mapNotNull { it.id }
            // One transaction takes a row lock per group (see findByIdForUpdate), so two accounts
            // being deleted at once would deadlock if they walked their shared groups in opposite
            // orders. Sorting gives every caller the same lock order, which cannot deadlock.
            .sorted()
            .forEach { groupId -> removeParticipantFromGroup(groupId, userId) }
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

        return addParticipantsToGroupInternal(group, group.id!!, setOf(requestedUserId), actorId = requestedUserId)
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

    @Transactional(readOnly = true)
    fun getTabEntries(groupId: GroupId): List<TabEntryDto> {
        return tabEntryRepository
            .findAllByGroupId(groupId)
            .map { it.toTabEntry().toTabEntryDto() }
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

        // One row per added member, not one per call: the feed is a list of things that happened to
        // people, and "Ann added Bo and Cy" is two membership facts. actorId differs from the target
        // whenever someone was invited rather than self-joining via an invite token.
        users.forEach { user ->
            recordMembershipChange(
                groupId = groupId,
                userId = user.userId,
                username = user.username,
                actorId = actorId,
                activityType = ActivityType.MEMBER_JOINED,
                membershipChangeType = MembershipChangeType.JOINED,
            )
        }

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

    /**
     * Writes a membership change to both stores.
     *
     * `group_activity` is what the client reads; `group_membership_history` is the audit trail its
     * own doc comment has always promised and which nothing wrote until now. They are kept in step
     * here rather than merged because the audit table records `performed_by_user_id` against a real
     * participant row, while the feed deliberately keeps no foreign keys at all.
     *
     * [username] is snapshotted into the feed so the row still renders once the participant is gone
     * — a claimed placeholder, or a group the member has since left.
     */
    private fun recordMembershipChange(
        groupId: GroupId,
        userId: UserId,
        username: String,
        actorId: UserId,
        activityType: ActivityType,
        membershipChangeType: MembershipChangeType,
    ) {
        groupActivityService.record(
            groupId = groupId,
            actorUserId = actorId,
            type = activityType,
            targetUserId = userId,
            targetUsername = username,
        )
        groupMembershipHistoryRepository.save(
            GroupMembershipHistoryEntity(
                groupId = groupId,
                userId = userId,
                changeType = membershipChangeType,
                performedByUserId = actorId,
                changedAt = Instant.now(),
            ),
        )
    }

    private fun activityChange(
        field: ActivityChangeField,
        oldValue: String?,
        newValue: String?,
    ): GroupActivityService.ActivityChange =
        GroupActivityService.ActivityChange(
            field = field,
            oldValue = oldValue,
            newValue = newValue,
        )

    private fun lastTabEntryForGroup(groupId: GroupId): TabEntry? {
        return tabEntryRepository
            .findLatestTabEntryByGroupIds(setOf(groupId))
            .firstOrNull()
            ?.toTabEntry()
    }
}
