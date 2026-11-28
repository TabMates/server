package de.tabmates.server.notification.api.dto

import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull

data class RegisterDeviceRequest(
    // Legacy FCM registration token. Builds released before FID support send only this.
    val token: String? = null,
    // Firebase Installation ID, delivered to the client by FCM's onRegistered callback.
    val fid: String? = null,
    @field:NotNull
    val platform: PlatformDto,
    // BCP-47 language tag (e.g. "en", "de"); the server localizes push content per device.
    @field:NotBlank
    val locale: String,
) {
    @get:AssertTrue(message = "token or fid is required, and neither may be blank")
    val hasTarget: Boolean
        get() = (token != null || fid != null) && token?.isBlank() != true && fid?.isBlank() != true
}

enum class PlatformDto {
    ANDROID,
    IOS,
    DESKTOP,
    WEB,
}
