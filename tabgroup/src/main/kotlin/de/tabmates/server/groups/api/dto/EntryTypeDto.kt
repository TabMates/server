package de.tabmates.server.groups.api.dto

/**
 * Which kind of tab entry an activity event refers to.
 *
 * A wire type of its own rather than the persistence enum: the JSON is part of the client contract
 * and must not shift because a column changes. Constants are serialized by name, so renaming one is
 * a breaking API change even though the compiler stays quiet.
 */
enum class EntryTypeDto {
    EXPENSE,
    INCOME,
    SETTLEMENT,
}
