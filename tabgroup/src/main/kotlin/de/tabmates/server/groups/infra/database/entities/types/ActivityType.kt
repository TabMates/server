package de.tabmates.server.groups.infra.database.entities.types

/**
 * What a `group_activity` row describes.
 *
 * Stored as a string (never an ordinal) because the client mirrors the whole log and matches on the
 * name; renumbering would silently reinterpret every already-synced row.
 */
enum class ActivityType {
    ENTRY_CREATED,
    ENTRY_UPDATED,
    ENTRY_DELETED,
    MEMBER_JOINED,
    MEMBER_LEFT,

    /**
     * Someone was removed from the group by another member — written only by
     * `GroupService.removeParticipant`, where actor and target are by definition different people.
     * A departure the member chose is [MEMBER_LEFT] instead; the feed keeps the two apart because
     * being removed and walking out read very differently to everyone else in the group.
     */
    MEMBER_REMOVED,
    GROUP_CREATED,
    GROUP_UPDATED,
}
