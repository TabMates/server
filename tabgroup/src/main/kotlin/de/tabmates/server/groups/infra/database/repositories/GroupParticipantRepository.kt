package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface GroupParticipantRepository : JpaRepository<GroupParticipantEntity, UserId> {
    fun findByUserIdIn(userIds: Set<UserId>): Set<GroupParticipantEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM GroupParticipantEntity p WHERE p.userId = :userId")
    fun findByUserIdForUpdate(userId: UserId): GroupParticipantEntity?

    /**
     * True while any foreign key in group_service still points at this participant (group
     * membership, group creator, tab entries, splits, tab-entry history, membership history,
     * recurring series, rules, template splits and exceptions).
     * A participant row (placeholder or anonymized DELETED user) may only be removed once this
     * returns false, otherwise the delete violates referential integrity. Covers every FK that
     * references group_participants — keep in sync if a new referencing column is added.
     */
    @Query(
        value = """
            SELECT EXISTS (
                SELECT 1 FROM group_service.group_participants_cross_ref WHERE user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.groups WHERE creator_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.tab_entries
                    WHERE creator_id = :userId OR paid_by_user_id = :userId OR received_by_user_id = :userId
                       OR last_modified_by_user_id = :userId OR deleted_by_user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.tab_entry_splits WHERE participant_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.tab_entry_history WHERE changed_by_user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.group_membership_history
                    WHERE user_id = :userId OR performed_by_user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.recurring_series WHERE created_by_user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.recurring_rules
                    WHERE paid_by_user_id = :userId OR received_by_user_id = :userId
                       OR created_by_user_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.recurring_template_splits WHERE participant_id = :userId
                UNION ALL
                SELECT 1 FROM group_service.recurring_exceptions WHERE created_by_user_id = :userId
            )
        """,
        nativeQuery = true,
    )
    fun isReferencedByAnyGroupData(
        @Param("userId") userId: UserId,
    ): Boolean

    /**
     * Placeholder and anonymized (DELETED) participants whose data lives in the given group —
     * the removal candidates when that group is deleted. Real (REGISTERED/ANONYMOUS) users are
     * never returned: they own an account-wide identity replica that must survive.
     */
    @Query(
        value = """
            SELECT p.user_id FROM group_service.group_participants p
            WHERE p.user_type IN ('PLACEHOLDER', 'DELETED')
              AND (
                  EXISTS (SELECT 1 FROM group_service.group_participants_cross_ref x
                          WHERE x.user_id = p.user_id AND x.group_id = :groupId)
               OR EXISTS (SELECT 1 FROM group_service.tab_entries te
                          WHERE te.group_id = :groupId
                            AND (te.creator_id = p.user_id OR te.paid_by_user_id = p.user_id
                                 OR te.received_by_user_id = p.user_id OR te.last_modified_by_user_id = p.user_id
                                 OR te.deleted_by_user_id = p.user_id))
               OR EXISTS (SELECT 1 FROM group_service.tab_entry_splits s
                          JOIN group_service.tab_entries te2 ON s.tab_entry_id = te2.id
                          WHERE te2.group_id = :groupId AND s.participant_id = p.user_id)
               OR EXISTS (SELECT 1 FROM group_service.tab_entry_history h
                          WHERE h.group_id = :groupId AND h.changed_by_user_id = p.user_id)
               OR EXISTS (SELECT 1 FROM group_service.recurring_series rs
                          WHERE rs.group_id = :groupId AND rs.created_by_user_id = p.user_id)
               OR EXISTS (SELECT 1 FROM group_service.recurring_rules rr
                          JOIN group_service.recurring_series rs2 ON rr.series_id = rs2.id
                          WHERE rs2.group_id = :groupId
                            AND (rr.paid_by_user_id = p.user_id OR rr.received_by_user_id = p.user_id
                                 OR rr.created_by_user_id = p.user_id))
               OR EXISTS (SELECT 1 FROM group_service.recurring_template_splits ts
                          JOIN group_service.recurring_rules rr2 ON ts.rule_id = rr2.id
                          JOIN group_service.recurring_series rs3 ON rr2.series_id = rs3.id
                          WHERE rs3.group_id = :groupId AND ts.participant_id = p.user_id)
               OR EXISTS (SELECT 1 FROM group_service.recurring_exceptions re
                          JOIN group_service.recurring_series rs4 ON re.series_id = rs4.id
                          WHERE rs4.group_id = :groupId AND re.created_by_user_id = p.user_id)
              )
        """,
        nativeQuery = true,
    )
    fun findCleanupCandidateIdsForGroup(
        @Param("groupId") groupId: GroupId,
    ): List<UserId>
}
