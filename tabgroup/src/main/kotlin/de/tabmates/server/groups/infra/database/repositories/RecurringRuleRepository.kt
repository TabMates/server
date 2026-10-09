package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.RecurringRuleEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.LocalDate

interface RecurringRuleRepository : JpaRepository<RecurringRuleEntity, RecurringRuleId> {
    /**
     * The newest revision of a series' template — the only one materialization ever reads.
     *
     * Ordered by [RecurringRuleEntity.sequenceNo] rather than by date, because a "this and future"
     * edit can legitimately start on the same day the current revision does.
     */
    @Query(
        """
        SELECT rr
        FROM RecurringRuleEntity rr
        WHERE rr.seriesId = :seriesId
        ORDER BY rr.sequenceNo DESC
        LIMIT 1
    """,
    )
    fun findLatestBySeriesId(seriesId: RecurringSeriesId): RecurringRuleEntity?

    fun findAllBySeriesIdIn(seriesIds: Set<RecurringSeriesId>): List<RecurringRuleEntity>

    @Modifying
    @Query(
        value = """
            INSERT INTO group_service.recurring_rules
                (id, series_id, sequence_no, title, description, amount, currency, exchange_rate,
                 paid_by_user_id, received_by_user_id, freq, interval_count,
                 start_date, until_date, occurrence_count, materialized_slot_count,
                 created_at, created_by_user_id)
            VALUES
                (:id, :seriesId, :sequenceNo, :title, :description, :amount, :currency, :exchangeRate,
                 :paidByUserId, :receivedByUserId, :freq, :intervalCount,
                 :startDate, :untilDate, :occurrenceCount, 0,
                 CURRENT_TIMESTAMP, :createdByUserId)
        """,
        nativeQuery = true,
    )
    @Suppress("LongParameterList")
    fun insertWithId(
        @Param("id") id: RecurringRuleId,
        @Param("seriesId") seriesId: RecurringSeriesId,
        @Param("sequenceNo") sequenceNo: Int,
        @Param("title") title: String,
        @Param("description") description: String,
        @Param("amount") amount: BigDecimal,
        @Param("currency") currency: String,
        @Param("exchangeRate") exchangeRate: BigDecimal?,
        @Param("paidByUserId") paidByUserId: UserId,
        @Param("receivedByUserId") receivedByUserId: UserId?,
        @Param("freq") freq: String,
        @Param("intervalCount") intervalCount: Int,
        @Param("startDate") startDate: LocalDate,
        @Param("untilDate") untilDate: LocalDate?,
        @Param("occurrenceCount") occurrenceCount: Int?,
        @Param("createdByUserId") createdByUserId: UserId,
    )

    /**
     * Rewrites every participant reference a claimed placeholder left behind, mirroring
     * `TabEntryRepository.reassignAllUserReferences`. Missing one of these columns would leave a
     * dangling foreign key the moment the placeholder row is deleted.
     */
    @Modifying
    @Query(
        """
        UPDATE RecurringRuleEntity rr
        SET rr.paidByUserId = CASE WHEN rr.paidByUserId = :oldUserId THEN :newUserId ELSE rr.paidByUserId END,
            rr.receivedByUserId =
                CASE WHEN rr.receivedByUserId = :oldUserId THEN :newUserId ELSE rr.receivedByUserId END,
            rr.createdByUserId = CASE WHEN rr.createdByUserId = :oldUserId THEN :newUserId ELSE rr.createdByUserId END
        WHERE rr.seriesId IN (
                SELECT rs.id FROM RecurringSeriesEntity rs WHERE rs.groupId = :groupId
            )
          AND (rr.paidByUserId = :oldUserId
           OR rr.receivedByUserId = :oldUserId
           OR rr.createdByUserId = :oldUserId)
    """,
    )
    fun reassignAllUserReferences(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int
}
