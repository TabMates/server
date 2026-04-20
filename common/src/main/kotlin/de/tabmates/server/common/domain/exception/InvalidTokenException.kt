package de.tabmates.server.common.domain.exception

open class InvalidTokenException(override val message: String) : RuntimeException(message)
