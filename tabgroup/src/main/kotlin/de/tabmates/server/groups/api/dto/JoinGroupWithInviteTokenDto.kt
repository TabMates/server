package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.UserId
import jakarta.validation.constraints.NotBlank

data class JoinGroupWithInviteTokenDto(
    @field:NotBlank
    val token: String,
    val claimPlaceholderUserId: UserId? = null,
)
