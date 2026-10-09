package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.RecurringExceptionId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.common.domain.type.UserId
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import java.time.Instant
import java.time.LocalDate

/**
 * A single occurrence a member chose to skip.
 *
 * Keyed off the series rather than the rule on purpose: a skip recorded today has to keep applying
 * after a later "this and future" edit swaps the rule underneath it, otherwise editing a schedule
 * would silently resurrect every date already skipped.
 *
 * The skipped slot is still consumed, so skipping one occurrence of a twelve-occurrence series
 * leaves eleven entries rather than pushing the end of the series out by a month.
 */
@Entity
@Table(
    name = "recurring_exceptions",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_recurring_exceptions_series_id",
            columnList = "series_id",
        ),
    ],
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_recurring_exceptions_series_date",
            columnNames = ["series_id", "occurrence_date"],
        ),
    ],
)
class RecurringExceptionEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: RecurringExceptionId? = null,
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
    /** The slot date being skipped, as the generator would have produced it. */
    @Column(name = "occurrence_date", nullable = false, updatable = false)
    var occurrenceDate: LocalDate,
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),
    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    var createdByUserId: UserId,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "created_by_user_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var createdBy: GroupParticipantEntity? = null,
)
