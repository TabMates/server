package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId

/**
 * A member or placeholder was removed by someone else, raised in-process so the cross-module
 * notifications can be published once the removal has actually committed.
 *
 * Carries the names and the audience outright rather than ids to look up later: by the time the
 * relay runs, the removal is done and the membership it describes no longer exists.
 */
data class GroupParticipantRemovedEvent(
    val groupId: GroupId,
    val groupName: String,
    val actorId: UserId,
    val actorUsername: String,
    val removedUserId: UserId,
    val removedUsername: String,
    /** The members left in the group — the removed user is told separately. */
    val remainingParticipantIds: Set<UserId>,
)
