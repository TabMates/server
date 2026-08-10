package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.GroupId
import java.time.Instant

/**
 * Account-wide sync payload for offline-first clients (GET /api/sync).
 *
 * With no `since` cursor it is a full snapshot; with a cursor it carries only what changed.
 *
 * - [serverTime] is the new cursor: the client stores it and sends it back as `since` next time.
 * - [groups] are the groups created or changed (metadata or membership) since the cursor.
 * - [activeGroupIds] is the full set of groups the user currently belongs to, so the client can
 *   prune any local group missing from the list (left/removed/deleted) without a tombstone table.
 * - [tabEntries] are the entries (including soft-deleted ones) changed since the cursor across all
 *   of the user's groups; soft-deleted entries carry a non-null `deletedAt` for the client to mirror.
 * - [recurringSeries] are the schedules created or changed since the cursor, active and ended alike.
 *   The entries they produce need no separate treatment — they are ordinary rows in [tabEntries]
 *   with a fresh `lastModifiedAt`. Only the schedule definitions are new surface, and clients need
 *   them to render an occurrence that is due but not yet written.
 */
data class SyncResponseDto(
    val serverTime: Instant,
    val groups: List<GroupDto>,
    val activeGroupIds: List<GroupId>,
    val tabEntries: List<TabEntryDto>,
    val recurringSeries: List<RecurringSeriesDto>,
)
