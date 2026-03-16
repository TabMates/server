package de.tabmates.server.user.api.dto

import de.tabmates.server.common.domain.type.UserId
import jakarta.validation.constraints.NotBlank

data class LoginAnonymousRequest(
    val userId: UserId,
    @field:NotBlank
    val password: String,
)
