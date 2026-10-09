package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.domain.model.TabEntry

/**
 * A recurring series produced an entry. Consumed by `TabGroupWebSocketHandler` after commit, never
 * before — the client must not be shown a row a rollback is about to remove.
 *
 * This is an in-process Spring event, and deliberately the *only* announcement a materialized entry
 * makes. Generated occurrences never publish a `TabGroupEvent` to the broker, so they reach an open
 * group screen live but never a push notification or a notification-stream toast: waking someone at
 * four in the morning for rent they already knew about is not a notification worth sending.
 *
 * Carries the fully built [tabEntry] rather than an id so the listener does no database work outside
 * the writing transaction.
 */
data class TabEntryMaterializedEvent(
    val groupId: GroupId,
    val tabEntry: TabEntry,
)
