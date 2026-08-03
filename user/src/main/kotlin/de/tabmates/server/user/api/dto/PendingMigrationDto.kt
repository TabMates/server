package de.tabmates.server.user.api.dto

/** Answer to an accepted migration request. Nothing has changed on the account yet. */
data class PendingMigrationDto(
    val pendingEmail: String,
)
