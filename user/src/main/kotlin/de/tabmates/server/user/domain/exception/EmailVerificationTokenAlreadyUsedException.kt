package de.tabmates.server.user.domain.exception

import de.tabmates.server.common.domain.exception.InvalidTokenException

class EmailVerificationTokenAlreadyUsedException : InvalidTokenException(
    "Email verification token has already been used",
)
