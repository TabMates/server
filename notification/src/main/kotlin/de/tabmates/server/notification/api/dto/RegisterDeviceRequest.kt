package de.tabmates.server.notification.api.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull

data class RegisterDeviceRequest(
    @field:NotBlank
    val token: String,
    @field:NotNull
    val platform: PlatformDto,
    // BCP-47 language tag (e.g. "en", "de"); the server localizes push content per device.
    @field:NotBlank
    val locale: String,
)

enum class PlatformDto {
    ANDROID,
    IOS,
    DESKTOP,
    WEB,
}
