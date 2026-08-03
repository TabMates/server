package de.tabmates.server.user.api.dto

/**
 * [pendingEmail] is an address the user has been mailed a confirmation link for and has not
 * clicked yet: the migration target for an anonymous user, the change-email target for a
 * registered one. Null when there is nothing outstanding.
 */
data class UserWithPendingEmailDto(
    val user: UserDto,
    val pendingEmail: String?,
)
