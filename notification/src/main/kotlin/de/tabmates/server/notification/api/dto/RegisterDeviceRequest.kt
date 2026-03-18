package de.tabmates.server.notification.api.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull

data class RegisterDeviceRequest(
    @field:NotBlank
    val token: String,
    @field:NotNull
    val platform: PlatformDto,
)

enum class PlatformDto {
    ANDROID,
}
