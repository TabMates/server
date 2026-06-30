package de.tabmates.server.groups.domain.event

import de.tabmates.server.common.domain.type.GroupId

/**
 * Raised whenever a group's tab entries are created, updated or deleted, so the cached
 * first-page tab-entry list for that group can be evicted. Without this, the cached list goes
 * stale and clients reconciling against it drop their just-created/edited entries.
 */
data class TabEntriesChangedEvent(
    val groupId: GroupId,
)
