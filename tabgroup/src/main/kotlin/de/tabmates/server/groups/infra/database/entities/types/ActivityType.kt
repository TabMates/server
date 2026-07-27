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
     * Defined but never emitted: there is no remove-another-member endpoint in this codebase.
     * `GroupService.removeParticipantFromGroup` is reached only from self-leave and from account
     * deletion, and both write [MEMBER_LEFT]. The constant exists because the client already
     * handles it, so a future removal endpoint needs no client release to become visible.
     */
    MEMBER_REMOVED,
    GROUP_CREATED,
    GROUP_UPDATED,
}
