package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.RecurringSeriesEntity
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface RecurringSeriesRepository : JpaRepository<RecurringSeriesEntity, RecurringSeriesId> {
    /**
     * Writes a new series under an id the caller chose, mirroring the rule and split inserts.
     *
     * Deliberately **not** `save`: the id column is `@GeneratedValue`, so Spring Data reads a
     * non-null id as "not new" and calls `merge` instead of `persist`. Merging a detached entity
     * whose row does not exist yet throws `StaleObjectStateException`, which is a 500 on the one
     * path that matters — a client creating a schedule under its own id so a retry cannot produce
     * a second one. `persist` is not reachable through `JpaRepository`, hence the native insert.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO group_service.recurring_series
                (id, group_id, entry_type, is_active, needs_attention,
                 created_at, created_by_user_id, updated_at)
            VALUES
                (:id, :groupId, :entryType, TRUE, FALSE,
                 :createdAt, :createdByUserId, :updatedAt)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: RecurringSeriesId,
        @Param("groupId") groupId: GroupId,
        @Param("entryType") entryType: String,
        @Param("createdByUserId") createdByUserId: UserId,
        @Param("createdAt") createdAt: Instant,
        @Param("updatedAt") updatedAt: Instant,
    )

    /**
     * Loads a series with its row locked for the rest of the transaction — the entry point for every
     * path that *changes* a schedule, and for the sweep that materializes it.
     *
     * Every one of those paths is read-then-write and `RecurringSeriesEntity` carries no `@Version`,
     * so without this lock two of them pass their checks against the same state and both act on it.
     * Two "this and future" edits both read the newest rule's `sequence_no` and both insert the next
     * one, which `uq_recurring_rules_series_sequence` rejects — the second member's edit is a 500 —
     * and both write `until_date` on the rule they are closing, so one edit is silently lost. A
     * repair racing the sweep is worse: the edit clears `needs_attention`, the sweep commits the
     * parking decision it made before the fix, and the series stays parked with a template that is
     * no longer broken.
     *
     * The sweep's `pg_try_advisory_xact_lock` does not cover any of this — it only keeps two sweeps
     * off the same series. Taking this lock first everywhere means the rule rows read afterwards are
     * uncontended, so `recurring_rules` needs no lock of its own.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT rs FROM RecurringSeriesEntity rs WHERE rs.id = :seriesId")
    fun findByIdForUpdate(
        @Param("seriesId") seriesId: RecurringSeriesId,
    ): RecurringSeriesEntity?

    /**
     * One page of series the sweep should look at: live, and not parked waiting on a human.
     *
     * Keyset-paged on [afterId] rather than by offset, because the sweep mutates the very predicate
     * it is paging over: a series that reaches its last occurrence is deactivated mid-run and drops
     * out of this result set, so every later series shifts up by one and an offset window steps
     * straight over them. Pass the last id of the previous page; the first call passes
     * [RecurrenceSweeper.SWEEP_START_CURSOR], which sorts below every real id.
     *
     * Returns ids rather than entities because each one is materialized in its own transaction —
     * handing the sweeper detached entities from a different persistence context would only invite
     * someone to mutate them outside it.
     */
    @Query(
        """
        SELECT rs.id
        FROM RecurringSeriesEntity rs
        WHERE rs.isActive = TRUE
          AND rs.needsAttention = FALSE
          AND rs.id > :afterId
        ORDER BY rs.id
    """,
    )
    fun findSweepCandidateIds(
        afterId: RecurringSeriesId,
        pageable: Pageable,
    ): List<RecurringSeriesId>

    /** Every series in the given groups, active or not — clients render ended ones too. */
    @Query(
        """
        SELECT rs
        FROM RecurringSeriesEntity rs
        WHERE rs.groupId IN :groupIds
    """,
    )
    fun findAllByGroupIdIn(groupIds: Set<GroupId>): List<RecurringSeriesEntity>

    /**
     * Delta counterpart of [findAllByGroupIdIn]. `updatedAt` is bumped by hand on every mutating
     * path, including materialization, because most changes are to child rows that would never
     * dirty the series itself.
     */
    @Query(
        """
        SELECT rs
        FROM RecurringSeriesEntity rs
        WHERE rs.updatedAt >= :since
          AND rs.groupId IN :groupIds
    """,
    )
    fun findAllByGroupIdInUpdatedAfter(
        groupIds: Set<GroupId>,
        since: Instant,
    ): List<RecurringSeriesEntity>

    fun findAllByGroupId(groupId: GroupId): List<RecurringSeriesEntity>

    /**
     * Backs the per-member quota. Counts active series only, so ending one frees its slot at once
     * and a finished schedule never counts against the owner forever.
     */
    fun countByCreatedByUserIdAndIsActiveTrue(createdByUserId: UserId): Long

    /** Rewrites the creator reference a claimed placeholder left behind. */
    @Modifying
    @Query(
        """
        UPDATE RecurringSeriesEntity rs
        SET rs.createdByUserId = :newUserId
        WHERE rs.groupId = :groupId
          AND rs.createdByUserId = :oldUserId
    """,
    )
    fun reassignCreator(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int

    /**
     * Moves the delta-sync cursor on a whole group's schedules without changing anything else.
     *
     * For the one caller that rewrites participant references in bulk: those updates land on rule,
     * split and exception rows, none of which [findAllByGroupIdInUpdatedAfter] looks at, so without
     * this a client holding a cursor never learns the templates changed.
     */
    @Modifying
    @Query(
        """
        UPDATE RecurringSeriesEntity rs
        SET rs.updatedAt = :now
        WHERE rs.groupId = :groupId
    """,
    )
    fun touchAllByGroupId(
        groupId: GroupId,
        now: Instant,
    ): Int
}
