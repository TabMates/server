package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.GroupEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface GroupRepository : JpaRepository<GroupEntity, GroupId> {
    /**
     * Loads a group with its row locked for the rest of the transaction — the entry point for every
     * path that *drops* a membership.
     *
     * Removing someone is read-then-write: the participant is found in the in-memory set, checked
     * against several rules, and only then removed. `GroupEntity` carries no `@Version`, so without
     * this lock two such transactions can both pass their checks against the same membership and
     * both act on it: one departure recorded as MEMBER_LEFT *and* MEMBER_REMOVED, duplicate
     * append-only activity rows, and notifications for a removal that happened once. Holding the
     * lock makes the second caller re-read after the first commits, where the participant is simply
     * gone and the normal not-found answer applies.
     *
     * No `JOIN FETCH` here: Postgres refuses `FOR UPDATE` on the nullable side of an outer join.
     * Callers are transactional, so `participants` initialises lazily under the same lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM GroupEntity g WHERE g.id = :groupId")
    fun findByIdForUpdate(
        @Param("groupId") groupId: GroupId,
    ): GroupEntity?

    @Query(
        """
        SELECT g
        FROM GroupEntity g
        LEFT JOIN FETCH g.participants
        LEFT JOIN FETCH g.creator
        WHERE g.id = :groupId
        AND EXISTS (
            SELECT 1
            FROM g.participants p
            WHERE p.userId = :userId
        )
    """,
    )
    fun findGroupById(
        groupId: GroupId,
        userId: UserId,
    ): GroupEntity?

    @Query(
        """
        SELECT g
        FROM GroupEntity g
        LEFT JOIN FETCH g.participants
        LEFT JOIN FETCH g.creator
        WHERE EXISTS (
            SELECT 1
            FROM g.participants p
            WHERE p.userId = :userId
        )
    """,
    )
    fun findAllByUserId(userId: UserId): List<GroupEntity>

    @Query(
        """
        SELECT g
        FROM GroupEntity g
        LEFT JOIN FETCH g.participants
        LEFT JOIN FETCH g.creator
        WHERE g.inviteToken = :inviteToken
    """,
    )
    fun findByInviteToken(inviteToken: String): GroupEntity?

    // Delta-sync counterpart of findAllByUserId: only groups (metadata or membership) changed at
    // or after the client's cursor. updatedAt is bumped on both metadata and membership changes.
    @Query(
        """
        SELECT g
        FROM GroupEntity g
        LEFT JOIN FETCH g.participants
        LEFT JOIN FETCH g.creator
        WHERE g.updatedAt >= :since
        AND EXISTS (
            SELECT 1
            FROM g.participants p
            WHERE p.userId = :userId
        )
    """,
    )
    fun findAllByUserIdUpdatedAfter(
        @Param("userId") userId: UserId,
        @Param("since") since: Instant,
    ): List<GroupEntity>

    // Lightweight id-only projection: the full set of groups the user currently belongs to, so the
    // client can prune groups it was removed from or that were deleted (no tombstone table needed).
    @Query(
        """
        SELECT g.id
        FROM GroupEntity g
        JOIN g.participants p
        WHERE p.userId = :userId
    """,
    )
    fun findAllGroupIdsByUserId(
        @Param("userId") userId: UserId,
    ): List<GroupId>
}
