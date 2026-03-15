package de.tabmates.server.user.domain.exception

class UserNotAnonymousException : RuntimeException(
    "The user is not an anonymous user and cannot be migrated.",
)
