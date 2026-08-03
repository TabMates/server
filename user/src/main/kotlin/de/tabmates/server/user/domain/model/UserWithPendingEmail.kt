package de.tabmates.server.user.domain.model

/**
 * A user together with an address they have been mailed a confirmation link for and not clicked
 * yet: the migration target for an anonymous user, the change-email target for a registered one.
 * Both mean the same thing to a client — "we mailed a link here" — so they share one field.
 * [pendingEmail] is null when there is nothing outstanding.
 */
data class UserWithPendingEmail(
    val user: User,
    val pendingEmail: String?,
)
