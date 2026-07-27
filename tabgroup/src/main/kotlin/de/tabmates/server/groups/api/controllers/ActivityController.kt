package de.tabmates.server.groups.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.groups.api.dto.ActivityFeedResponseDto
import de.tabmates.server.groups.service.GroupActivityService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The account-wide group activity feed, paged by an append-only sequence cursor.
 *
 * Sits next to `/api/sync` rather than inside it: sync reconciles *current state* by id and can
 * safely re-deliver a row, this endpoint streams *history* where every row must arrive exactly
 * once and in order. The client mirrors the whole feed, then keeps up over the websocket's
 * `ACTIVITY_EVENT` messages.
 */
@RestController
@RequestMapping("/api/activity")
class ActivityController(
    private val groupActivityService: GroupActivityService,
) {
    @GetMapping
    fun activity(
        @RequestParam("since", required = false) since: Long? = null,
        @RequestParam("limit", required = false) limit: Int? = null,
    ): ActivityFeedResponseDto {
        return groupActivityService.feed(requestedUserId, since, limit)
    }
}
