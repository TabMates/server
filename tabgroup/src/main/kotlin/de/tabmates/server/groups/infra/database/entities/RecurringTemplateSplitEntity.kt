package de.tabmates.server.groups.infra.database.entities

import de.tabmates.server.common.domain.type.RecurringRuleId
import de.tabmates.server.common.domain.type.RecurringTemplateSplitId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.infra.database.entities.types.SplitType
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
import java.math.BigDecimal

/**
 * A participant's share in a recurring template, copied verbatim into every occurrence the rule
 * produces. Structurally identical to [TabEntrySplitEntity], which is the point — a materialized
 * occurrence must be indistinguishable from a hand-created entry.
 *
 * [resolvedAmount] is validated against the rule's amount once, when the revision is created, and
 * then simply copied. The amount is fixed for the whole revision, so there is nothing to reconcile
 * per occurrence and no rounding logic that could drift from what the client computed.
 */
@Entity
@Table(
    name = "recurring_template_splits",
    schema = "group_service",
    indexes = [
        Index(
            name = "idx_recurring_template_split_rule_id",
            columnList = "rule_id",
        ),
        Index(
            name = "idx_recurring_template_split_participant_id",
            columnList = "participant_id",
        ),
    ],
)
class RecurringTemplateSplitEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: RecurringTemplateSplitId? = null,
    @Column(name = "rule_id", nullable = false)
    var ruleId: RecurringRuleId,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "rule_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    @OnDelete(action = OnDeleteAction.CASCADE)
    var rule: RecurringRuleEntity? = null,
    /**
     * The participant who owes money in this split.
     */
    @Column(name = "participant_id", nullable = false)
    var participantId: UserId,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "participant_id",
        nullable = false,
        insertable = false,
        updatable = false,
    )
    var participant: GroupParticipantEntity? = null,
    /**
     * The type of split calculation used.
     * All splits for a single rule should have the same split type.
     */
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var splitType: SplitType,
    /**
     * The value used for split calculation. Interpretation depends on [splitType]:
     * - EQUAL: ignored (can be null or 0)
     * - EXACT_AMOUNT: the exact amount this participant owes
     * - PERCENTAGE: the percentage (0-100) this participant pays
     * - SHARES: the number of shares this participant has
     */
    @Column(nullable = false, precision = 19, scale = 4)
    var value: BigDecimal,
    /**
     * The computed actual amount this participant owes after applying the split calculation.
     */
    @Column(nullable = false, precision = 19, scale = 4)
    var resolvedAmount: BigDecimal,
)
