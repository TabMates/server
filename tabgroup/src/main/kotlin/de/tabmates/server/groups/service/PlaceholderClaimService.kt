package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.exception.ParticipantIsNotPlaceholderException
import de.tabmates.server.groups.domain.exception.PlaceholderNotFoundException
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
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
import de.tabmates.server.groups.infra.snapshot.SplitsSnapshotCodec
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Service
class PlaceholderClaimService(
    private val groupParticipantRepository: GroupParticipantRepository,
    private val tabEntryRepository: TabEntryRepository,
    private val tabEntrySplitRepository: TabEntrySplitRepository,
    private val tabEntryHistoryRepository: TabEntryHistoryRepository,
    private val groupActivityRepository: GroupActivityRepository,
    private val groupMembershipHistoryRepository: GroupMembershipHistoryRepository,
    private val recurringSeriesRepository: RecurringSeriesRepository,
    private val recurringRuleRepository: RecurringRuleRepository,
    private val recurringTemplateSplitRepository: RecurringTemplateSplitRepository,
    private val recurringExceptionRepository: RecurringExceptionRepository,
) {
    @Transactional
    fun reassignAndDeletePlaceholder(
        group: GroupEntity,
        placeholderUserId: UserId,
        claimerUserId: UserId,
    ) {
        val groupId = group.id!!

        val placeholder =
            groupParticipantRepository.findByUserIdForUpdate(placeholderUserId)
                ?: throw PlaceholderNotFoundException(placeholderUserId)

        if (placeholder.userType != UserTypeDatabase.PLACEHOLDER) {
            throw ParticipantIsNotPlaceholderException(placeholderUserId)
        }

        if (group.participants.none { it.userId == placeholderUserId }) {
            throw PlaceholderNotFoundException(placeholderUserId)
        }

        tabEntryRepository.reassignAllUserReferences(groupId, placeholderUserId, claimerUserId)
        tabEntrySplitRepository.reassignParticipant(groupId, placeholderUserId, claimerUserId)
        tabEntryHistoryRepository.reassignAllUserReferences(groupId, placeholderUserId, claimerUserId)
        // Activity rows hold no foreign key, so they would not block the delete below — but they
        // would keep pointing at an id that no longer resolves to anyone, leaving the client unable
        // to name the actor. Membership history is the opposite case: its user columns *are*
        // foreign keys, and the placeholder always has a JOINED row (it was added via
        // addNewParticipantsToGroup), so without this remap the delete fails outright.
        groupActivityRepository.reassignAllUserReferences(groupId, placeholderUserId, claimerUserId)
        groupMembershipHistoryRepository.reassignAllUserReferences(groupId, placeholderUserId, claimerUserId)
        // Recurring schedules point at participants the same way entries do, and their columns are
        // foreign keys too. Missed here, claiming a placeholder that a schedule pays or splits
        // between would fail the delete below — and a schedule that survived would keep generating
        // entries against an id nobody can resolve.
        val remappedRecurringRows =
            recurringRuleRepository.reassignAllUserReferences(groupId, placeholderUserId, claimerUserId) +
                recurringTemplateSplitRepository.reassignParticipant(groupId, placeholderUserId, claimerUserId) +
                recurringSeriesRepository.reassignCreator(groupId, placeholderUserId, claimerUserId) +
                recurringExceptionRepository.reassignCreator(groupId, placeholderUserId, claimerUserId)
        // Three of those four updates land on child rows, which leaves recurring_series.updated_at
        // untouched — and that column is the whole of the delta-sync cursor for schedules. Without
        // this bump a client that syncs with a `since` keeps the old template forever, still naming
        // a participant id the delete below is about to remove.
        if (remappedRecurringRows > 0) {
            recurringSeriesRepository.touchAllByGroupId(groupId, Instant.now())
        }
        rewriteSplitsSnapshots(groupId, placeholderUserId, claimerUserId)

        group.participants = group.participants - placeholder
        groupParticipantRepository.delete(placeholder)
    }

    private fun rewriteSplitsSnapshots(
        groupId: GroupId,
        placeholderUserId: UserId,
        claimerUserId: UserId,
    ) {
        val placeholderIdString = placeholderUserId.toString()
        val claimerIdString = claimerUserId.toString()
        val affectedRows =
            tabEntryHistoryRepository.findBySplitsSnapshotContaining(groupId, placeholderIdString)
        affectedRows.forEach { row ->
            val splits = SplitsSnapshotCodec.parse(row.splitsSnapshot)
            val rewritten =
                splits.map { snapshot ->
                    if (snapshot.participantId == placeholderIdString) {
                        snapshot.copy(participantId = claimerIdString)
                    } else {
                        snapshot
                    }
                }
            row.splitsSnapshot = SplitsSnapshotCodec.write(rewritten)
        }
    }
}
