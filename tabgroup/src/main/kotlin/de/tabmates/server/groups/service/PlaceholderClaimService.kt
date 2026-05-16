package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.exception.ParticipantIsNotPlaceholderException
import de.tabmates.server.groups.domain.exception.PlaceholderNotFoundException
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryHistoryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntrySplitRepository
import de.tabmates.server.groups.infra.snapshot.SplitsSnapshotCodec
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class PlaceholderClaimService(
    private val groupParticipantRepository: GroupParticipantRepository,
    private val tabEntryRepository: TabEntryRepository,
    private val tabEntrySplitRepository: TabEntrySplitRepository,
    private val tabEntryHistoryRepository: TabEntryHistoryRepository,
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
