package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.UserId
import jakarta.validation.constraints.Size

data class CreateGroupRequestDto(
    @field:Size(max = 100)
    val otherParticipantUserIds: List<UserId>,
)
