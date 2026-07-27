package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.GroupMembershipHistoryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.GroupMembershipHistoryEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface GroupMembershipHistoryRepository :
    JpaRepository<GroupMembershipHistoryEntity, GroupMembershipHistoryId> {
    /**
     * Placeholder claim. Unlike `group_activity`, this table *does* foreign-key both user columns to
     * `group_participants`, so without this remap `PlaceholderClaimService`'s delete of the
     * placeholder row fails outright on a referential-integrity violation — a placeholder added via
     * `GroupService.addNewParticipantsToGroup` always has a JOINED row here. Mirrors
     * [TabEntryHistoryRepository.reassignAllUserReferences] and is called alongside it.
     */
    @Modifying
    @Query(
        """
        UPDATE GroupMembershipHistoryEntity h
        SET h.userId = CASE WHEN h.userId = :oldUserId THEN :newUserId ELSE h.userId END,
            h.performedByUserId = CASE WHEN h.performedByUserId = :oldUserId THEN :newUserId ELSE h.performedByUserId END
        WHERE h.groupId = :groupId
          AND (h.userId = :oldUserId OR h.performedByUserId = :oldUserId)
    """,
    )
    fun reassignAllUserReferences(
        @Param("groupId") groupId: GroupId,
        @Param("oldUserId") oldUserId: UserId,
        @Param("newUserId") newUserId: UserId,
    ): Int
}
