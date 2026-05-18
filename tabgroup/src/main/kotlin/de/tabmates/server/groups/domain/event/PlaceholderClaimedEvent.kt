package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId

data class PlaceholderClaimedEvent(
    val groupId: GroupId,
    val claimerUserId: UserId,
    val placeholderUserId: UserId,
)
