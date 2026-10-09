package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.converters.CurrencyConverter
import de.tabmates.server.groups.infra.database.entities.types.RecurrenceFrequencyDatabase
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
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

/**
 * One revision of a series' template and schedule.
 *
 * Revisions are append-only and ordered by [sequenceNo]. A "this and future" edit closes the current
 * revision ([untilDate] = the day before the edit takes effect) and inserts the next one, so already
 * materialized occurrences keep the template they were built from and the resume cursor survives.
 *
 * Materialization only ever reads the newest revision. Backlog left un-materialized on a revision
 * that is then superseded is deliberately abandoned: replaying it would apply a template the user
 * has already replaced, days after they replaced it.
 */
@Entity
@Table(
    name = "recurring_rules",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_recurring_rules_series_id",
            columnList = "series_id",
        ),
        Index(
            name = "idx_recurring_rules_paid_by_user_id",
            columnList = "paid_by_user_id",
        ),
    ],
)
class RecurringRuleEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: RecurringRuleId? = null,
    @Column(name = "series_id", nullable = false, updatable = false)
    var seriesId: RecurringSeriesId,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "series_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    @OnDelete(action = OnDeleteAction.CASCADE)
    var series: RecurringSeriesEntity? = null,
    /** Position in the series' revision chain, starting at 0. Unique per series. */
    @Column(name = "sequence_no", nullable = false, updatable = false)
    var sequenceNo: Int,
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
     * Fallback rate only. Every occurrence resolves its own rate when it is materialized; this is
     * what that falls back to when the lookup fails, so a sweep never blocks on the currency API.
     */
    @Column(name = "exchange_rate", nullable = true, precision = 19, scale = 8)
    var exchangeRate: BigDecimal? = null,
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
     * The participant who receives the money. Non-null only for SETTLEMENT series.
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
     * How each participant's share is worked out. Copied verbatim into every occurrence, and empty
     * for SETTLEMENT series, which have no splits.
     */
    @OneToMany(
        mappedBy = "rule",
        cascade = [CascadeType.ALL],
        orphanRemoval = true,
        fetch = FetchType.EAGER,
    )
    var templateSplits: MutableList<RecurringTemplateSplitEntity> = mutableListOf(),
    @Column(nullable = false, length = 10)
    @Enumerated(EnumType.STRING)
    var freq: RecurrenceFrequencyDatabase,
    /** Repeat every N periods of [freq]; 1 means every period. Always positive. */
    @Column(name = "interval_count", nullable = false)
    var intervalCount: Int,
    /**
     * The first occurrence, and the anchor every later occurrence date is computed from. Validated
     * as not in the past when the revision is created — a series never backfills history.
     */
    @Column(name = "start_date", nullable = false)
    var startDate: LocalDate,
    /** Inclusive last date the revision may produce. Mutually exclusive with [occurrenceCount]. */
    @Column(name = "until_date", nullable = true)
    var untilDate: LocalDate? = null,
    /**
     * How many occurrences the revision may produce in total, counting skipped ones. Mutually
     * exclusive with [untilDate]; both null means the series never ends on its own.
     */
    @Column(name = "occurrence_count", nullable = true)
    var occurrenceCount: Int? = null,
    /**
     * Resume cursor: how many slots have been consumed, counting those a skip left empty. A slot
     * index rather than a date, so "a skipped occurrence still uses up one of the rule's N" and
     * resuming after a capped run are both plain integer arithmetic.
     */
    @Column(name = "materialized_slot_count", nullable = false)
    var materializedSlotCount: Int = 0,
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
)
