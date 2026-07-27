package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.GroupActivityChangeId
import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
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
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction

/**
 * One changed field of an `ENTRY_UPDATED` / `GROUP_UPDATED` event, so the client can render
 * "changed the amount from 12.00 to 14.50" instead of a bare "edited".
 *
 * Values are stored as strings rather than typed columns because the fields have different types
 * (money, dates, currency codes, user ids) and the client only ever displays them. Ids stay raw ids
 * — see [ActivityChangeField]. 512 chars rather than 255 so the longest thing that can appear, a
 * tab entry's 256-char description, fits without truncation.
 *
 * Modelled as a separate table rather than JSON on [GroupActivityEntity] so the rows cascade away
 * with their parent and stay queryable.
 */
@Entity
@Table(
    name = "group_activity_change",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_group_activity_change_activity",
            columnList = "activity_id",
        ),
    ],
)
class GroupActivityChangeEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: GroupActivityChangeId? = null,
    @Column(name = "activity_id", nullable = false)
    var activityId: GroupActivityId,
    /**
     * Never read — mapped only so the dev profile's `ddl-auto: update` emits the same
     * `ON DELETE CASCADE` foreign key the Flyway migration creates in production.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "activity_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    @OnDelete(action = OnDeleteAction.CASCADE)
    var activity: GroupActivityEntity? = null,
    @Column(name = "field", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    var field: ActivityChangeField,
    /** Null for [ActivityChangeField.SPLITS], which is a flag rather than a diff. */
    @Column(name = "old_value", length = 512)
    var oldValue: String? = null,
    @Column(name = "new_value", length = 512)
    var newValue: String? = null,
)
