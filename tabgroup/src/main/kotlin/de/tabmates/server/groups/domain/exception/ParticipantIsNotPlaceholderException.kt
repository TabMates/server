package de.tabmates.server.groups.domain.exception

import de.tabmates.server.common.domain.type.UserId

class ParticipantIsNotPlaceholderException(userId: UserId) :
    RuntimeException("Participant $userId is not a placeholder")
