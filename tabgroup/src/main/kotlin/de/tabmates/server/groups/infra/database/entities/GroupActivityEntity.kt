package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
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
import org.hibernate.annotations.Generated
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import org.hibernate.generator.EventType
import java.math.BigDecimal
import java.time.Instant

/**
 * One append-only row per thing that happened in a group — the activity feed the client mirrors in
 * its entirety and replays offline.
 *
 * This is not a second copy of [TabEntryHistoryEntity]. That table stores the *state* of an entry
 * after each change (a snapshot, keyed by version); this one stores the *events themselves*,
 * including membership and group-metadata changes that have no entry at all, in a single ordered
 * stream the client can page through with one cursor.
 *
 * ## Why the user/entry id columns have no foreign keys
 *
 * `tab_entry_history.changed_by_user_id` does FK to `group_participants`, and that FK is the reason
 * `TabEntryHistoryRepository.deleteByGroupId` exists and has to be called by hand from
 * `GroupService.deleteGroupAndCleanup` — otherwise the history rows keep the group's participants
 * un-deletable. Repeating that here would mean a second manual cleanup step and a second way to
 * block participant removal.
 *
 * Instead: [groupId] cascades from `groups`, and [actorUserId] / [targetUserId] / [tabEntryId] are
 * plain UUIDs. [targetUsername] is denormalized so a row still renders after the participant row is
 * gone (a claimed placeholder, a hard-deleted user). For the same reason `group_activity` is
 * deliberately absent from `GroupParticipantRepository.isReferencedByAnyGroupData` — that query
 * guards foreign keys, and this table has none.
 */
@Entity
@Table(
    name = "group_activity",
    schema = "group_service",
    indexes = [
        // The feed query: everything in the user's groups above their cursor, in seq order.
        Index(
            name = "idx_group_activity_group_seq",
            columnList = "group_id,seq",
        ),
    ],
)
class GroupActivityEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: GroupActivityId? = null,
    /**
     * The client's cursor. Assigned by the database so it is globally ordered across groups, which
     * lets one account-wide `since` value page the whole account.
     *
     * `columnDefinition` is load-bearing: the dev profile builds the schema from this entity
     * (`ddl-auto: update`, Flyway off) and would otherwise create a plain `bigint` with no default,
     * which cannot work for a column Hibernate never writes. Production validates against the
     * Flyway DDL, where `BIGSERIAL` reports back as `bigint` and matches this `Long`.
     *
     * [Generated] on insert makes Hibernate read the assigned value back on flush — the websocket
     * broadcast needs it before the transaction commits.
     */
    @Generated(event = [EventType.INSERT])
    @Column(
        name = "seq",
        nullable = false,
        unique = true,
        updatable = false,
        columnDefinition = "BIGSERIAL",
    )
    var seq: Long? = null,
    @Column(name = "group_id", nullable = false)
    var groupId: GroupId,
    /**
     * Never read — mapped only so the dev profile's `ddl-auto: update` emits the same
     * `ON DELETE CASCADE` foreign key the Flyway migration creates in production. Without it the
     * two schemas would disagree and a group deleted in dev would leave orphaned activity rows.
     */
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
     * Display only. Ordering is always by [seq]: clocks can go backwards, and two events in the
     * same millisecond would be indistinguishable.
     */
    @Column(name = "occurred_at", nullable = false)
    var occurredAt: Instant,
    /**
     * Who caused the event — the editor, the inviter, the joiner, the leaver.
     */
    @Column(name = "actor_user_id", nullable = false)
    var actorUserId: UserId,
    @Column(name = "type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    var type: ActivityType,
    /**
     * Set for `ENTRY_*` events. Not a foreign key: entries are soft-deleted and survive, but a
     * hard-deleted group takes its entries with it while this row is cascaded away anyway.
     */
    @Column(name = "tab_entry_id")
    var tabEntryId: TabEntryId? = null,
    @Column(name = "entry_type", length = 12)
    @Enumerated(EnumType.STRING)
    var entryType: EntryTypeDatabase? = null,
    /**
     * Snapshot at event time, so "Bob deleted 'Pizza'" still reads correctly after a later rename
     * or after the entry is gone.
     */
    @Column(name = "entry_title", length = 255)
    var entryTitle: String? = null,
    @Column(name = "amount", precision = 19, scale = 4)
    var amount: BigDecimal? = null,
    @Column(name = "currency", length = 3)
    var currency: String? = null,
    /**
     * Set for `MEMBER_*` events: the member the event is about, which is not the [actorUserId] when
     * someone else did the inviting.
     */
    @Column(name = "target_user_id")
    var targetUserId: UserId? = null,
    /**
     * Snapshot of [targetUserId]'s name, so the row survives that participant's removal.
     *
     * Account deletion rewrites this (see `GroupParticipantService.anonymizeOrDeleteParticipant`):
     * an append-only log that denormalizes a username would otherwise keep the real name forever
     * and defeat the erasure the rest of the cascade performs.
     */
    @Column(name = "target_username", length = 255)
    var targetUsername: String? = null,
    /**
     * The `tab_entries.version` this event produced, so a client can line an event up with the
     * matching `tab_entry_history` snapshot.
     */
    @Column(name = "entry_version")
    var entryVersion: Int? = null,
)
