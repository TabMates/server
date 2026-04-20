package de.tabmates.server.user.domain.exception

import de.tabmates.server.common.domain.exception.InvalidTokenException

class EmailVerificationTokenExpiredException : InvalidTokenException("Email verification token has expired")
