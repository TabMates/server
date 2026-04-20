package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.validation.ValidCurrency
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class CreateGroupRequestDto(
    @field:NotBlank
    @field:Size(max = 255)
    val title: String,
    @field:Size(max = 1000)
    val description: String? = null,
    @field:ValidCurrency
    val defaultCurrencyCode: String,
    @field:Size(max = 100)
    val otherParticipantUserIds: List<UserId>,
)
