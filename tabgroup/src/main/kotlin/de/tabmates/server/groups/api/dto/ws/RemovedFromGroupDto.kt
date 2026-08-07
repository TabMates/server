package de.tabmates.server.groups.api.dto.ws

import de.tabmates.server.common.domain.type.GroupId

/**
 * Only the group id: the recipient was a member a moment ago, so their client still holds the
 * group's name and members and can say who they lost access to without another round trip.
 */
data class RemovedFromGroupDto(
    val groupId: GroupId,
)
