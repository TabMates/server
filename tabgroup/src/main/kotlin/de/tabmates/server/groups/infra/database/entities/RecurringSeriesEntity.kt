package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import java.time.Instant

/**
 * The stable identity of a repeating entry.
 *
 * The template itself lives in [RecurringRuleEntity], of which a series owns an append-only chain —
 * editing the schedule "from date X onwards" appends a revision rather than mutating one, so this
 * row's id keeps identifying the same repetition for its whole life. That matters because both a
 * skipped date ([RecurringExceptionEntity]) and a materialized occurrence
 * (`tab_entries.recurring_series_id`) point here and must survive every edit.
 *
 * The sweeper's partial candidate index (`is_active AND NOT needs_attention`) is declared in Flyway
 * only: JPA cannot express a filtered index, and `ddl-auto: validate` does not check indexes.
 */
@Entity
@Table(
    name = "recurring_series",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_recurring_series_group_id",
            columnList = "group_id",
        ),
        Index(
            name = "idx_recurring_series_created_by_user_id",
            columnList = "created_by_user_id",
        ),
        Index(
            name = "idx_recurring_series_group_id_updated_at",
            columnList = "group_id,updated_at",
        ),
    ],
)
class RecurringSeriesEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: RecurringSeriesId? = null,
    @Column(name = "group_id", nullable = false, updatable = false)
    var groupId: GroupId,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "group_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    @OnDelete(action = OnDeleteAction.CASCADE)
    var group: GroupEntity? = null,
    /**
     * Fixed for the life of the series. Changing whether a schedule is an expense, an income or a
     * settlement would change the shape of every occurrence it has already produced, so it is not
     * an edit the API offers.
     */
    @Column(name = "entry_type", nullable = false, length = 12, updatable = false)
    @Enumerated(EnumType.STRING)
    var entryType: EntryTypeDatabase,
    /**
     * False once the series has ended, whether a member ended it or the rule reached its own
     * `until`/`count` limit. Ending a series never touches the entries it already produced.
     */
    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,
    /**
     * The template is broken and a human must fix it: the payer or a split participant is no longer
     * a member of the group, so materializing would attribute money to a non-member. The sweeper
     * skips the series until a "this and future" edit repairs it.
     *
     * Deliberately not set by a run hitting its cap — [RecurringRuleEntity.materializedSlotCount]
     * alone lets the next run continue where this one stopped.
     */
    @Column(name = "needs_attention", nullable = false)
    var needsAttention: Boolean = false,
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),
    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    var createdByUserId: UserId,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "created_by_user_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var createdBy: GroupParticipantEntity,
    /**
     * Rolls up any change to this series or to its rules, exceptions and materialization progress,
     * so delta sync can hand clients a changed schedule with one cursor.
     *
     * Deliberately **not** `@UpdateTimestamp`: most changes here are to child rows, which never
     * dirty this entity, so Hibernate would leave the timestamp stale exactly when it matters.
     * Every mutating service path sets it by hand.
     */
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
)
