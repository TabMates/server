package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringExceptionId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.RecurringExceptionEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.LocalDate

interface RecurringExceptionRepository :
    JpaRepository<RecurringExceptionEntity, RecurringExceptionId> {
    fun findAllBySeriesId(seriesId: RecurringSeriesId): List<RecurringExceptionEntity>

    fun findAllBySeriesIdIn(seriesIds: Set<RecurringSeriesId>): List<RecurringExceptionEntity>

    fun existsBySeriesIdAndOccurrenceDate(
        seriesId: RecurringSeriesId,
        occurrenceDate: LocalDate,
    ): Boolean

    fun deleteBySeriesIdAndOccurrenceDate(
        seriesId: RecurringSeriesId,
        occurrenceDate: LocalDate,
    ): Int

    /** Rewrites the creator reference a claimed placeholder left behind. */
    @Modifying
    @Query(
        """
        UPDATE RecurringExceptionEntity re
        SET re.createdByUserId = :newUserId
        WHERE re.createdByUserId = :oldUserId
          AND re.seriesId IN (
              SELECT rs.id FROM RecurringSeriesEntity rs WHERE rs.groupId = :groupId
          )
    """,
    )
    fun reassignCreator(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int
}
