package de.tabmates.server.notification.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.notification.api.dto.DeviceTokenDto
import de.tabmates.server.notification.api.dto.RegisterDeviceRequest
import de.tabmates.server.notification.api.mappers.toDeviceTokenDto
import de.tabmates.server.notification.api.mappers.toPlatform
import de.tabmates.server.notification.service.PushNotificationService
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/notification")
class DeviceTokenController(
    private val pushNotificationService: PushNotificationService,
) {
    @PostMapping("/register")
    fun registerDeviceToken(
        @Valid @RequestBody body: RegisterDeviceRequest,
    ): DeviceTokenDto {
        return pushNotificationService
            .registerDevice(
                userId = requestedUserId,
                token = body.token,
                fid = body.fid,
                platform = body.platform.toPlatform(),
                locale = body.locale,
            ).toDeviceTokenDto()
    }

    // The path segment is either the device's FID or its legacy token.
    @DeleteMapping("/{target}")
    fun unregisterDeviceToken(
        @PathVariable("target") target: String,
    ) {
        pushNotificationService.unregisterDevice(
            userId = requestedUserId,
            target = target,
        )
    }
}
