package de.tabmates.server.user.api.controllers

import de.tabmates.server.user.api.config.IpRateLimit
import de.tabmates.server.user.api.dto.AppVersionDto
import de.tabmates.server.user.domain.exception.UnknownClientPlatformException
import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.infra.clientversion.ClientVersionPolicyStore
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.TimeUnit

/**
 * Tells a client what the server expects of it, so it can prompt for an optional update on cold
 * start instead of waiting to be rejected.
 *
 * The route and the response field names are **the client's**, not this codebase's:
 * `features/appupdate` in `TabMates/app` already calls `GET /api/app-version?platform=<p>` and binds
 * [AppVersionDto], deriving forced/optional/up-to-date itself. Released builds already call it, so
 * renaming anything here breaks exactly the clients that can no longer be updated.
 *
 * Deliberately reachable from anywhere: unauthenticated (`SecurityConfig`), exempt from the API key
 * (`ApiKeyFilter.SKIP_PATHS`) and never version-gated (`ClientVersionFilter.SKIP_PATHS`). A client
 * that has just been blocked has to be able to read the thing that explains how to fix itself.
 */
@RestController
@RequestMapping("/api/app-version")
class AppVersionController(
    private val policyStore: ClientVersionPolicyStore,
) {
    @GetMapping
    @IpRateLimit(requests = 120, duration = 1, unit = TimeUnit.MINUTES)
    fun appVersion(
        @RequestParam(required = false) platform: String?,
    ): ResponseEntity<AppVersionDto> {
        val parsed =
            ClientPlatform.fromWireName(platform)
                ?: throw UnknownClientPlatformException(
                    "Unknown platform \"$platform\"; expected one of " +
                        ClientPlatform.entries.joinToString { it.wireName },
                )

        val policy =
            policyStore.policyFor(parsed)
                ?: throw UnknownClientPlatformException(
                    "No update URL is configured for \"${parsed.wireName}\".",
                )

        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
            .body(
                AppVersionDto(
                    latestVersion = policyStore.latest().toString(),
                    minSupportedVersion = policy.minSupported.toString(),
                    updateUrl = policy.updateUrl,
                ),
            )
    }
}
