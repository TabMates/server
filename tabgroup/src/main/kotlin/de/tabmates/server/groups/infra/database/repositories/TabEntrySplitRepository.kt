package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.TabEntrySplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

interface TabEntrySplitRepository : JpaRepository<TabEntrySplitEntity, TabEntrySplitId> {
    @Modifying
    @Query(
        value = """
            INSERT INTO group_service.tab_entry_splits
                (id, tab_entry_id, participant_id, split_type, value, resolved_amount)
            VALUES
                (:id, :tabEntryId, :participantId, :splitType, :value, :resolvedAmount)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: TabEntrySplitId,
        @Param("tabEntryId") tabEntryId: TabEntryId,
        @Param("participantId") participantId: UserId,
        @Param("splitType") splitType: String,
        @Param("value") value: BigDecimal,
        @Param("resolvedAmount") resolvedAmount: BigDecimal,
    )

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
