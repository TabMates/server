package de.tabmates.server.groups.api.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class UpdateGroupRequestDto(
    @field:NotBlank
    @field:Size(max = 255)
    val title: String,
    @field:Size(max = 1000)
    val description: String? = null,
)
