package de.tabmates.server.user.domain.exception

import java.lang.RuntimeException

class SameEmailException : RuntimeException(
    "The new email address cannot be the same as the current email address.",
)
