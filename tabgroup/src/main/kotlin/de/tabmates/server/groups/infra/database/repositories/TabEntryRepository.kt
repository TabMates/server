package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.TabEntryEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Slice
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

interface TabEntryRepository : JpaRepository<TabEntryEntity, TabEntryId> {
    @Query(
        """
        SELECT te
        FROM TabEntryEntity te
        WHERE te.groupId = :groupId
        AND (te.entryDate < :beforeDate
             OR (te.entryDate = :beforeDate AND te.createdAt < :beforeCreatedAt))
        ORDER BY te.entryDate DESC, te.createdAt DESC
    """,
    )
    fun findByGroupIdBeforeEntryDate(
        groupId: GroupId,
        beforeDate: LocalDate,
        beforeCreatedAt: Instant,
        pageable: Pageable,
    ): Slice<TabEntryEntity>

    @Query(
        """
        SELECT te
        FROM TabEntryEntity te
        WHERE te.groupId = :groupId
        ORDER BY te.entryDate DESC, te.createdAt DESC
    """,
    )
    fun findFirstPageByGroupId(
        groupId: GroupId,
        pageable: Pageable,
    ): Slice<TabEntryEntity>

    // Full snapshot for account-wide sync: every entry (incl. soft-deleted) across all groups the
    // user belongs to. Deleted rows are intentionally returned so clients can mirror deletions.
    @Query(
        """
        SELECT te
        FROM TabEntryEntity te
        WHERE te.groupId IN (
            SELECT g.id
            FROM GroupEntity g
            JOIN g.participants p
            WHERE p.userId = :userId
        )
    """,
    )
    fun findAllByUserGroups(userId: UserId): List<TabEntryEntity>

    // Delta counterpart: only entries changed at or after the client's cursor. lastModifiedAt is
    // bumped on create, update and soft-delete, so this covers all three change kinds.
    @Query(
        """
        SELECT te
        FROM TabEntryEntity te
        WHERE te.lastModifiedAt >= :since
        AND te.groupId IN (
            SELECT g.id
            FROM GroupEntity g
            JOIN g.participants p
            WHERE p.userId = :userId
        )
    """,
    )
    fun findByUserGroupsModifiedAfter(
        userId: UserId,
        since: Instant,
    ): List<TabEntryEntity>

    @Query(
        """
        SELECT te
        FROM TabEntryEntity te
        LEFT JOIN FETCH te.creator
        WHERE te.groupId IN :groupIds
            AND (te.createdAt, te.id) = (
                SELECT te2.createdAt, te2.id
                FROM TabEntryEntity te2
                WHERE te2.groupId = te.groupId
                ORDER BY te2.createdAt DESC
                LIMIT 1
            )
    """,
    )
    fun findLatestTabEntryByGroupIds(groupIds: Set<GroupId>): List<TabEntryEntity>

    @Modifying
    @Query(
        value = """
            INSERT INTO group_service.tab_entries
                (id, title, description, amount, currency, exchange_rate, entry_type, entry_date,
                 group_id, creator_id, paid_by_user_id, received_by_user_id,
                 created_at, last_modified_at, last_modified_by_user_id,
                 version, deleted_at, deleted_by_user_id)
            VALUES
                (:id, :title, :description, :amount, :currency, :exchangeRate, :entryType, :entryDate,
                 :groupId, :creatorId, :paidByUserId, :receivedByUserId,
                 CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :lastModifiedByUserId,
                 1, NULL, NULL)
        """,
        nativeQuery = true,
    )
    fun insertWithId(
        @Param("id") id: TabEntryId,
        @Param("title") title: String,
        @Param("description") description: String,
        @Param("amount") amount: BigDecimal,
        @Param("currency") currency: String,
        @Param("exchangeRate") exchangeRate: BigDecimal?,
        @Param("entryType") entryType: String,
        @Param("entryDate") entryDate: LocalDate,
        @Param("groupId") groupId: GroupId,
        @Param("creatorId") creatorId: UserId,
        @Param("paidByUserId") paidByUserId: UserId,
        @Param("receivedByUserId") receivedByUserId: UserId?,
        @Param("lastModifiedByUserId") lastModifiedByUserId: UserId,
    )

    @Modifying
    @Query(
        """
        UPDATE TabEntryEntity te
        SET te.creatorId = CASE WHEN te.creatorId = :oldUserId THEN :newUserId ELSE te.creatorId END,
            te.paidByUserId = CASE WHEN te.paidByUserId = :oldUserId THEN :newUserId ELSE te.paidByUserId END,
            te.receivedByUserId = CASE WHEN te.receivedByUserId = :oldUserId THEN :newUserId ELSE te.receivedByUserId END,
            te.lastModifiedByUserId = CASE WHEN te.lastModifiedByUserId = :oldUserId THEN :newUserId ELSE te.lastModifiedByUserId END,
            te.deletedByUserId = CASE WHEN te.deletedByUserId = :oldUserId THEN :newUserId ELSE te.deletedByUserId END,
            te.lastModifiedAt = CURRENT_TIMESTAMP,
            te.version = te.version + 1
        WHERE te.groupId = :groupId
          AND (te.creatorId = :oldUserId
           OR te.paidByUserId = :oldUserId
           OR te.receivedByUserId = :oldUserId
           OR te.lastModifiedByUserId = :oldUserId
           OR te.deletedByUserId = :oldUserId)
    """,
    )
    fun reassignAllUserReferences(
        groupId: GroupId,
        oldUserId: UserId,
        newUserId: UserId,
    ): Int
}
