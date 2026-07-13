package de.tabmates.server.user.api.dto

import de.tabmates.server.user.api.util.ValidEmail
import jakarta.validation.constraints.NotBlank

data class ChangeEmailRequest(
    @field:ValidEmail
    val newEmail: String,
    @field:NotBlank
    val password: String,
)
