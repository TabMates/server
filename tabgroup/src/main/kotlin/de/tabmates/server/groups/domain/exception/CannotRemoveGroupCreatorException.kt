package de.tabmates.server.groups.domain.exception

/**
 * Deliberately not a [de.tabmates.server.common.domain.exception.ForbiddenException] subtype: the
 * common handler answers that one with a plain FORBIDDEN code, which would swallow the specific
 * reason the client needs to tell the user why this member cannot be removed.
 */
class CannotRemoveGroupCreatorException :
    RuntimeException("The group creator cannot be removed from the group")
