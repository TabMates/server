package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.dto.ActivityFeedResponseDto
import de.tabmates.server.groups.api.mappers.toActivityEventDto
import de.tabmates.server.groups.domain.event.ActivityRecordedEvent
import de.tabmates.server.groups.domain.exception.InvalidActivityRequestException
import de.tabmates.server.groups.infra.database.entities.GroupActivityChangeEntity
import de.tabmates.server.groups.infra.database.entities.GroupActivityEntity
import de.tabmates.server.groups.infra.database.entities.types.ActivityChangeField
import de.tabmates.server.groups.infra.database.entities.types.ActivityType
import de.tabmates.server.groups.infra.database.entities.types.EntryTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupActivityChangeRepository
import de.tabmates.server.groups.infra.database.repositories.GroupActivityRepository
import jakarta.persistence.EntityManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant

/**
 * Owns the append-only group activity log: the single place a row is written, and the read side
 * behind `GET /api/activity`.
 *
 * Modelled on [SyncService] — same "give the client everything it needs to go offline" intent —
 * but with a different cursor. `/api/sync` reconciles current state by id under last-write-wins, so
 * a timestamp cursor and re-delivering a row are both harmless. The activity log is a *history*:
 * every row matters exactly once and must never be skipped, which needs a strictly ordered cursor.
 */
@Service
class GroupActivityService(
    private val groupActivityRepository: GroupActivityRepository,
    private val groupActivityChangeRepository: GroupActivityChangeRepository,
    private val applicationEventPublisher: ApplicationEventPublisher,
    private val entityManager: EntityManager,
) {
    /**
     * Writes one activity row (plus its [changes]) and schedules the websocket broadcast.
     *
     * [Propagation.MANDATORY] rather than a new transaction, and enforced rather than merely
     * documented: the row must live and die with the mutation it describes, and the sequence lock
     * below is only worth anything if it is held until that mutation commits. A caller without a
     * transaction fails loudly here instead of silently writing activity for a change that rolled
     * back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun record(
        groupId: GroupId,
        actorUserId: UserId,
        type: ActivityType,
        tabEntryId: TabEntryId? = null,
        entryType: EntryTypeDatabase? = null,
        entryTitle: String? = null,
        amount: BigDecimal? = null,
        currency: String? = null,
        targetUserId: UserId? = null,
        targetUsername: String? = null,
        entryVersion: Int? = null,
        changes: List<ActivityChange> = emptyList(),
    ) {
        lockSequence()

        val activity =
            groupActivityRepository.saveAndFlush(
                GroupActivityEntity(
                    groupId = groupId,
                    occurredAt = Instant.now(),
                    actorUserId = actorUserId,
                    type = type,
                    tabEntryId = tabEntryId,
                    entryType = entryType,
                    entryTitle = entryTitle,
                    amount = amount,
                    currency = currency,
                    targetUserId = targetUserId,
                    targetUsername = targetUsername,
                    entryVersion = entryVersion,
                ),
            )

        val changeEntities =
            changes.map { change ->
                GroupActivityChangeEntity(
                    activityId = activity.id!!,
                    field = change.field,
                    oldValue = change.oldValue,
                    newValue = change.newValue,
                )
            }
        groupActivityChangeRepository.saveAll(changeEntities)

        applicationEventPublisher.publishEvent(
            ActivityRecordedEvent(
                groupId = groupId,
                event = activity.toActivityEventDto(changeEntities),
            ),
        )
    }

    /**
     * One page of the caller's activity feed, oldest first.
     *
     * [since] is exclusive: the client sends back the last `seq` it stored, and must not be handed
     * it again. A null [since] starts from the beginning of the log.
     *
     * readOnly for the same reason as [SyncService.sync] — everything is read inside one session.
     */
    @Transactional(readOnly = true)
    fun feed(
        userId: UserId,
        since: Long?,
        limit: Int?,
    ): ActivityFeedResponseDto {
        val effectiveLimit = resolveLimit(limit)

        // One extra row is the whole pagination mechanism: if it comes back there is another page,
        // and no COUNT over the log is needed to say so.
        val rows =
            groupActivityRepository.findFeedPage(
                userId = userId,
                since = since ?: BEFORE_FIRST_SEQ,
                pageable = PageRequest.of(0, effectiveLimit + 1),
            )

        val hasMore = rows.size > effectiveLimit
        val page = if (hasMore) rows.take(effectiveLimit) else rows

        val changesByActivityId =
            if (page.isEmpty()) {
                emptyMap()
            } else {
                groupActivityChangeRepository
                    .findByActivityIdIn(page.mapNotNull { it.id })
                    .groupBy { it.activityId }
            }

        val events = page.map { it.toActivityEventDto(changesByActivityId[it.id].orEmpty()) }

        return ActivityFeedResponseDto(
            events = events,
            nextCursor = events.lastOrNull()?.seq,
            hasMore = hasMore,
        )
    }

    private fun resolveLimit(limit: Int?): Int {
        if (limit == null) return DEFAULT_LIMIT
        if (limit <= 0) {
            throw InvalidActivityRequestException("limit must be greater than zero")
        }
        return minOf(limit, MAX_LIMIT)
    }

    /**
     * Serialises activity inserts across the whole server for the rest of the calling transaction.
     *
     * `seq` is a BIGSERIAL, so it is handed out at INSERT time, not at COMMIT time. Without this
     * lock two concurrent writers can take seq 5 and 6 and then commit in the opposite order — and
     * a client that polls in between sees only 6, stores it as its cursor, and can never ask for 5
     * again. A permanent hole in a log whose entire purpose is to be mirrored completely.
     *
     * Holding the lock from insert until commit makes seq order and commit order the same thing.
     * The cost is real but small: the critical section is a single insert, and writes here are
     * human-paced (someone adding or editing an expense), not machine-paced.
     */
    private fun lockSequence() {
        // pg_advisory_xact_lock returns void, so the driver hands back one row holding a null.
        // resultList tolerates that; singleResult would trip Kotlin's non-null platform type.
        entityManager
            .createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)")
            .setParameter("lockKey", ACTIVITY_SEQ_LOCK_KEY)
            .resultList
    }

    /**
     * A field that changed, for `ENTRY_UPDATED` / `GROUP_UPDATED`.
     *
     * Both values are null for [ActivityChangeField.SPLITS] — see [ActivityChangeField].
     */
    data class ActivityChange(
        val field: ActivityChangeField,
        val oldValue: String? = null,
        val newValue: String? = null,
    )

    companion object {
        // seq starts at 1, so "no cursor" is anything below it.
        private const val BEFORE_FIRST_SEQ = 0L

        private const val DEFAULT_LIMIT = 200

        // Caps how much one request can pull. A client with an empty mirror pages instead.
        private const val MAX_LIMIT = 500

        // Arbitrary but fixed: advisory locks are just a namespace of bigints, and this one is
        // owned exclusively by group_activity's sequence. Never reuse it elsewhere.
        private const val ACTIVITY_SEQ_LOCK_KEY = 7_312_004_918_233_770_001L
    }
}
