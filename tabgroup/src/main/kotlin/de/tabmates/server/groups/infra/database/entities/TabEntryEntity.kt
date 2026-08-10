package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.converters.CurrencyConverter
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Convert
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
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import org.hibernate.annotations.UpdateTimestamp
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/**
 * Represents an expense entry within a group.
 *
 * This entity stores the current state of an expense. Historical changes
 * are tracked in [TabEntryHistoryEntity].
 *
 * Key features:
 * - Soft delete support via [deletedAt] field
 * - Optimistic locking via [version] field
 * - Flexible expense splitting via [splits] relationship
 * - Full audit trail with [lastModifiedAt] and [lastModifiedByUserId]
 */
@Entity
@Table(
    name = "tab_entries",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_tab_entry_group_id_created_at",
            columnList = "group_id,created_at DESC",
        ),
        Index(
            name = "idx_tab_entry_group_id_entry_date",
            columnList = "group_id,entry_date DESC,created_at DESC",
        ),
        Index(
            name = "idx_tab_entry_group_id_deleted_at",
            columnList = "group_id,deleted_at",
        ),
    ],
)
class TabEntryEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: TabEntryId? = null,
    @Column(nullable = false)
    var title: String,
    @Column(nullable = false, length = 256)
    var description: String,
    @Column(nullable = false, precision = 19, scale = 4)
    var amount: BigDecimal,
    @Column(nullable = false, length = 3)
    @Convert(converter = CurrencyConverter::class)
    var currency: Currency,
    /**
     * Exchange rate locked in when the entry was created (or its currency last changed):
     * units of the group's default currency per 1 unit of [currency]. Null when the entry is in
     * the group's own currency, no rate was available at creation, or the row predates the
     * feature and hasn't been backfilled — clients then fall back to live rates.
     */
    @Column(name = "exchange_rate", nullable = true, precision = 19, scale = 8)
    var exchangeRate: BigDecimal? = null,
    /**
     * Whether this entry represents an expense (money flowing out) or an income (money flowing in).
     */
    @Column(name = "entry_type", nullable = false, length = 12)
    @Enumerated(EnumType.STRING)
    var entryType: EntryTypeDatabase,
    /**
     * The calendar date on which this entry actually happened (set by the client),
     * as opposed to [createdAt] which is when the record was created on the server.
     */
    @Column(name = "entry_date", nullable = false)
    var entryDate: LocalDate,
    @Column(
        name = "group_id",
        nullable = false,
        updatable = false,
    )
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
    @Column(name = "creator_id", nullable = false, updatable = false)
    var creatorId: UserId,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "creator_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var creator: GroupParticipantEntity,
    @Column(name = "paid_by_user_id", nullable = false)
    var paidByUserId: UserId,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "paid_by_user_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var paidBy: GroupParticipantEntity,
    /**
     * The participant who received the money. Non-null only for SETTLEMENT entries.
     */
    @Column(name = "received_by_user_id", nullable = true)
    var receivedByUserId: UserId? = null,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "received_by_user_id",
        nullable = true,
        insertable = false,
        updatable = false,
    )
    var receivedBy: GroupParticipantEntity? = null,
    /**
     * How this expense is split among participants.
     * Each split defines how much each participant owes.
     */
    @OneToMany(
        mappedBy = "tabEntry",
        cascade = [CascadeType.ALL],
        orphanRemoval = true,
        fetch = FetchType.EAGER,
    )
    var splits: MutableList<TabEntrySplitEntity> = mutableListOf(),
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
    @UpdateTimestamp
    var lastModifiedAt: Instant = Instant.now(),
    @Column(name = "last_modified_by_user_id", nullable = false)
    var lastModifiedByUserId: UserId,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "last_modified_by_user_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var lastModifiedBy: GroupParticipantEntity,
    /**
     * Version for optimistic locking and history tracking.
     * Incremented on each update.
     */
    @Version
    @Column(nullable = false)
    var version: Int = 1,
    /**
     * When this expense was deleted (soft delete).
     * Null means the expense is active.
     */
    @Column(nullable = true)
    var deletedAt: Instant? = null,
    /**
     * User who deleted this expense.
     * Null if not deleted.
     */
    @Column(name = "deleted_by_user_id", nullable = true)
    var deletedByUserId: UserId? = null,
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(
        name = "deleted_by_user_id",
        nullable = true,
        insertable = false,
        updatable = false,
    )
    var deletedBy: GroupParticipantEntity? = null,
    /**
     * The recurring series that produced this entry, or null for a hand-created one. Set once when
     * the entry is materialized and never changed — see [recurringOccurrenceDate].
     */
    @Column(name = "recurring_series_id", nullable = true, updatable = false)
    var recurringSeriesId: RecurringSeriesId? = null,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "recurring_series_id",
        nullable = true,
        insertable = false,
        updatable = false,
    )
    @OnDelete(action = OnDeleteAction.CASCADE)
    var recurringSeries: RecurringSeriesEntity? = null,
    /**
     * Which slot of [recurringSeriesId] this entry filled.
     *
     * Deliberately separate from [entryDate], and deliberately immutable: a materialized occurrence
     * is an ordinary entry whose date the user may edit freely, and that edit must not reopen the
     * slot for regeneration. Together with [recurringSeriesId] this is what the unique index makes
     * unique, so the sweeper and a client promoting an offline placeholder can never both create it.
     */
    @Column(name = "recurring_occurrence_date", nullable = true, updatable = false)
    var recurringOccurrenceDate: LocalDate? = null,
) {
    val isDeleted: Boolean
        get() = deletedAt != null
}
