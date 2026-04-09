package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId

data class GroupMetadataChangedEvent(
    val groupId: GroupId,
)
