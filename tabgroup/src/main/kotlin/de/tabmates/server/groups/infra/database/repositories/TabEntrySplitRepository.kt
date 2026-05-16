package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntrySplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface TabEntrySplitRepository : JpaRepository<TabEntrySplitEntity, TabEntrySplitId> {
    @Modifying
    @Query(
        """
        UPDATE TabEntrySplitEntity s
        SET s.participantId = :newUserId
        WHERE s.participantId = :oldUserId
          AND s.tabEntryId IN (
              SELECT te.id FROM TabEntryEntity te WHERE te.groupId = :groupId
          )
    """,
    )
    fun reassignParticipant(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int
}
