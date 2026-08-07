package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId

data class GroupParticipantLeftEvent(
    val groupId: GroupId,
    val userId: UserId,
    /**
     * Who removed [userId], or null when they left on their own (self-leave and the
     * account-deletion cascade). Set means the departure was not their doing, which is the only
     * case where the leaver's own sessions still need to be told about it.
     */
    val removedByUserId: UserId? = null,
)
