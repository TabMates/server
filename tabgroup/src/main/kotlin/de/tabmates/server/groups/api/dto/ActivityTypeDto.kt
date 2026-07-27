package de.tabmates.server.groups.api.dto

/**
 * What an activity event describes.
 *
 * A wire type of its own rather than the persistence enum, for the same reason as [EntryTypeDto]:
 * the JSON is the client contract and must not move when a column does. Adding a constant here is
 * backwards compatible — clients tolerate a name they do not know — but renaming one is not.
 */
enum class ActivityTypeDto {
    ENTRY_CREATED,
    ENTRY_UPDATED,
    ENTRY_DELETED,
    MEMBER_JOINED,
    MEMBER_LEFT,
    MEMBER_REMOVED,
    GROUP_CREATED,
    GROUP_UPDATED,
}
