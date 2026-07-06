package de.tabmates.server.groups.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.groups.api.dto.SyncResponseDto
import de.tabmates.server.groups.service.SyncService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/**
 * Account-wide offline sync. One endpoint serves both the initial full snapshot (no `since`) and
 * incremental catch-up (`since` = the `serverTime` cursor from the previous response).
 */
@RestController
@RequestMapping("/api/sync")
class SyncController(
    private val syncService: SyncService,
) {
    @GetMapping
    fun sync(
        @RequestParam("since", required = false) since: Instant? = null,
    ): SyncResponseDto {
        return syncService.sync(requestedUserId, since)
    }
}
