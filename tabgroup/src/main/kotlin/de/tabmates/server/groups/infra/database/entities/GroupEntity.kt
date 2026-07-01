package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.infra.database.converters.CurrencyConverter
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToMany
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp
import java.time.Instant
import java.util.Currency

@Entity
@Table(
    name = "groups",
    schema = "group_service",
)
class GroupEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: GroupId? = null,
    @Column(nullable = false, length = 255)
    var title: String,
    @Column(nullable = true, length = 1000)
    var description: String? = null,
    @Column(name = "default_currency", nullable = false, length = 3)
    @Convert(converter = CurrencyConverter::class)
    var defaultCurrency: Currency,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "creator_id", nullable = false)
    var creator: GroupParticipantEntity,
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "group_participants_cross_ref",
        schema = "group_service",
        joinColumns = [JoinColumn(name = "group_id")],
        inverseJoinColumns = [JoinColumn(name = "user_id")],
        indexes = [
            // Answers efficiently: Who is in the group X?
            Index(
                name = "idx_group_participant_group_id_user_id",
                columnList = "group_id,user_id",
                unique = true,
            ),
            // Answers efficiently: What group is user X in?
            Index(
                name = "idx_group_participant_user_id_group_id",
                columnList = "user_id,group_id",
                unique = true,
            ),
        ],
    )
    var participants: Set<GroupParticipantEntity> = emptySet(),
    @Column(name = "invite_token", nullable = false, length = 43, unique = true)
    var inviteToken: String,
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
    // Bumped on metadata edits automatically via @UpdateTimestamp. Membership changes only mutate
    // the participants join table (which does not dirty this entity), so those service methods set
    // updatedAt explicitly. Drives the account-wide delta sync (GET /api/sync?since=).
    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
)
