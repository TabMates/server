package de.tabmates.server.common.domain.events.tabgroup

import de.tabmates.server.common.domain.events.TabMatesEvent
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import java.time.Instant
import java.util.UUID

sealed class TabGroupEvent(
    override val eventId: String = UUID.randomUUID().toString(),
    override val exchange: String = TabGroupEventConstants.TABGROUP_EXCHANGE,
    override val occurredAt: Instant = Instant.now(),
) : TabMatesEvent {
    data class NewEntry(
        val creatorId: UserId,
        val creatorUsername: String,
        val userIdsInGroup: Set<UserId>,
        val groupId: GroupId,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_NEW_ENTRY,
    ) : TabGroupEvent(), TabMatesEvent
}
