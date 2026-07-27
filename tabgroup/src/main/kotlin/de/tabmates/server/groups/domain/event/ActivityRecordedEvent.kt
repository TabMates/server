package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.api.dto.ActivityEventDto

/**
 * An activity row was written. Consumed by `TabGroupWebSocketHandler` after commit, never before —
 * the client must not be told about a row a rollback is about to remove.
 *
 * Carries the fully built [event] rather than just an id so the listener does no database work
 * outside the writing transaction.
 */
data class ActivityRecordedEvent(
    val groupId: GroupId,
    val event: ActivityEventDto,
)
