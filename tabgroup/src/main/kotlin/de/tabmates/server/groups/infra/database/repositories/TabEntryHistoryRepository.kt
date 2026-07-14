package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryHistoryId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.TabEntryHistoryEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Slice
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant

interface TabEntryHistoryRepository : JpaRepository<TabEntryHistoryEntity, TabEntryHistoryId> {
    @Query(
        """
        SELECT te
        FROM TabEntryHistoryEntity te
        WHERE te.groupId = :groupId
        AND te.changedAt < :before
        ORDER BY te.changedAt DESC
    """,
    )
    fun findByGroupIdBefore(
        groupId: GroupId,
        before: Instant,
        pageable: Pageable,
    ): Slice<TabEntryHistoryEntity>

    @Query(
        """
        SELECT te
        FROM TabEntryHistoryEntity te
        WHERE te.tabEntryId = :tabEntryId
        ORDER BY te.version DESC
    """,
    )
    fun findByTabEntryId(tabEntryId: TabEntryId): List<TabEntryHistoryEntity>

    // tab_entry_history has no ON DELETE CASCADE from groups (unlike tab_entries), so its rows must
    // be removed explicitly when a group is deleted — otherwise they linger as stale audit data and
    // their changed_by_user_id FK keeps the group's participants un-deletable.
    @Modifying
    @Query("DELETE FROM TabEntryHistoryEntity h WHERE h.groupId = :groupId")
    fun deleteByGroupId(groupId: GroupId): Int

    @Modifying
    @Query(
        """
        UPDATE TabEntryHistoryEntity h
        SET h.changedByUserId = CASE WHEN h.changedByUserId = :oldUserId THEN :newUserId ELSE h.changedByUserId END,
            h.paidByUserId = CASE WHEN h.paidByUserId = :oldUserId THEN :newUserId ELSE h.paidByUserId END,
            h.receivedByUserId = CASE WHEN h.receivedByUserId = :oldUserId THEN :newUserId ELSE h.receivedByUserId END,
            h.creatorId = CASE WHEN h.creatorId = :oldUserId THEN :newUserId ELSE h.creatorId END
        WHERE h.groupId = :groupId
          AND (h.changedByUserId = :oldUserId
           OR h.paidByUserId = :oldUserId
           OR h.receivedByUserId = :oldUserId
           OR h.creatorId = :oldUserId)
    """,
    )
    fun reassignAllUserReferences(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int

    @Query(
        """
        SELECT te
        FROM TabEntryHistoryEntity te
        WHERE te.groupId = :groupId
          AND te.splitsSnapshot LIKE CONCAT('%', :participantId, '%')
        """,
    )
    fun findBySplitsSnapshotContaining(
        groupId: GroupId,
        participantId: String,
    ): List<TabEntryHistoryEntity>
}
