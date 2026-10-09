package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.domain.model.RecurringSeries

/**
 * A member created, edited, skipped an occurrence of, un-skipped or ended a schedule. Consumed by
 * `TabGroupWebSocketHandler` after commit, never before — the client must not be shown a schedule a
 * rollback is about to undo.
 *
 * This exists because a schedule changes what *every* member's group screen should be projecting,
 * not just the editor's. Without it that change reaches everyone else only on their next
 * `/api/sync`, which for a client holding a healthy socket means its next reconnect — potentially
 * hours of showing occurrences that are no longer coming.
 *
 * Like [TabEntryMaterializedEvent], this is an in-process Spring event and deliberately never a
 * `TabGroupEvent`: it reaches an open screen but never a push notification. Someone else adjusting
 * the rent schedule is worth redrawing a list for, not worth a buzz.
 *
 * Carries the fully built [series] rather than an id so the listener does no database work outside
 * the writing transaction.
 */
data class RecurringSeriesChangedEvent(
    val groupId: GroupId,
    val series: RecurringSeries,
)
