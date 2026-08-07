package de.tabmates.server.groups.domain.exception

class CannotRemoveSelfException :
    RuntimeException("Use the leave endpoint to remove yourself from a group")
