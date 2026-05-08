package de.tabmates.server.groups.api.dto

import jakarta.validation.constraints.NotBlank

data class JoinGroupWithInviteTokenDto(
    @field:NotBlank
    val token: String,
)
