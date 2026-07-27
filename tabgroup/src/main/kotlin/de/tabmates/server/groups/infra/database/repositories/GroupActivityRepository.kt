package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.GroupActivityEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface GroupActivityRepository : JpaRepository<GroupActivityEntity, GroupActivityId> {
    /**
     * The activity feed page: everything above the client's cursor in the groups it currently
     * belongs to, oldest first.
     *
     * `seq > :since` is deliberately exclusive — the client stores the last seq it saw and must not
     * be handed it again. Scoping is by *current* membership, and no join-date filter is applied:
     * a new member sees the group's whole story, consistent with already being able to see every
     * past expense and balance.
     *
     * Callers pass a [Pageable] of `limit + 1` so they can detect a further page without a count
     * query.
     */
    @Query(
        """
        SELECT a
        FROM GroupActivityEntity a
        WHERE a.seq > :since
        AND a.groupId IN (
            SELECT g.id
            FROM GroupEntity g
            JOIN g.participants p
            WHERE p.userId = :userId
        )
        ORDER BY a.seq ASC
    """,
    )
    fun findFeedPage(
        @Param("userId") userId: UserId,
        @Param("since") since: Long,
        pageable: Pageable,
    ): List<GroupActivityEntity>

    /**
     * Placeholder claim: a real user took over a placeholder participant, which is then deleted.
     * Activity rows have no foreign key to hold them back, so nothing fails — they would simply
     * point at an id that no longer resolves to a name on the client. Mirrors
     * [TabEntryHistoryRepository.reassignAllUserReferences] and is called from the same place.
     *
     * [GroupActivityEntity.targetUsername] is intentionally left alone: it is the name as it was at
     * event time, and at that time the member really was the placeholder.
     */
    @Modifying
    @Query(
        """
        UPDATE GroupActivityEntity a
        SET a.actorUserId = CASE WHEN a.actorUserId = :oldUserId THEN :newUserId ELSE a.actorUserId END,
            a.targetUserId = CASE WHEN a.targetUserId = :oldUserId THEN :newUserId ELSE a.targetUserId END
        WHERE a.groupId = :groupId
          AND (a.actorUserId = :oldUserId OR a.targetUserId = :oldUserId)
    """,
    )
    fun reassignAllUserReferences(
        @Param("groupId") groupId: GroupId,
        @Param("oldUserId") oldUserId: UserId,
        @Param("newUserId") newUserId: UserId,
    ): Int

    /**
     * Account deletion. The feed denormalizes the member's name so a row survives their removal,
     * which means erasure has to reach in here too — otherwise the one place that is append-only
     * would be the one place that keeps the real username forever.
     */
    @Modifying
    @Query(
        """
        UPDATE GroupActivityEntity a
        SET a.targetUsername = :anonymizedUsername
        WHERE a.targetUserId = :userId
    """,
    )
    fun anonymizeTargetUsername(
        @Param("userId") userId: UserId,
        @Param("anonymizedUsername") anonymizedUsername: String,
    ): Int
}
