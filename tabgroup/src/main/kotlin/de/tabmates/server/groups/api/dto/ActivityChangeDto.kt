package de.tabmates.server.groups.api.dto

/**
 * A single before/after pair on an update event.
 *
 * [oldValue] / [newValue] are both null for `SPLITS`, which is a "the split distribution changed"
 * flag rather than a diff. `PAID_BY` / `RECEIVED_BY` carry raw user ids — the client resolves names
 * from its own participant table so a later rename cannot make an old row lie.
 */
data class ActivityChangeDto(
    val field: ActivityChangeFieldDto,
    val oldValue: String? = null,
    val newValue: String? = null,
)
