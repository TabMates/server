package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringTemplateSplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.RecurringTemplateSplitEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

interface RecurringTemplateSplitRepository :
    JpaRepository<RecurringTemplateSplitEntity, RecurringTemplateSplitId> {
    @Modifying
    @Query(
        value = """
            INSERT INTO group_service.recurring_template_splits
                (id, rule_id, participant_id, split_type, value, resolved_amount)
            VALUES
                (:id, :ruleId, :participantId, :splitType, :value, :resolvedAmount)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: RecurringTemplateSplitId,
        @Param("ruleId") ruleId: RecurringRuleId,
        @Param("participantId") participantId: UserId,
        @Param("splitType") splitType: String,
        @Param("value") value: BigDecimal,
        @Param("resolvedAmount") resolvedAmount: BigDecimal,
    )

    /** Mirrors `TabEntrySplitRepository.reassignParticipant` for a claimed placeholder. */
    @Modifying
    @Query(
        """
        UPDATE RecurringTemplateSplitEntity ts
        SET ts.participantId = :newUserId
        WHERE ts.participantId = :oldUserId
          AND ts.ruleId IN (
              SELECT rr.id
              FROM RecurringRuleEntity rr
              WHERE rr.seriesId IN (
                  SELECT rs.id FROM RecurringSeriesEntity rs WHERE rs.groupId = :groupId
              )
          )
    """,
    )
    fun reassignParticipant(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int
}
