package de.tabmates.server.groups.domain.exception

import de.tabmates.server.common.domain.type.UserId

class PlaceholderNotFoundException(userId: UserId) :
    RuntimeException("Placeholder participant $userId not found in group")
