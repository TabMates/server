package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import java.math.BigDecimal
import java.time.Instant

/**
 * One event in the group activity feed.
 *
 * The exact same shape is returned by `GET /api/activity` and pushed as the `ACTIVITY_EVENT`
 * websocket payload, so the client needs exactly one mapper for both paths.
 *
 * [amount] is a [BigDecimal] and therefore serializes as a bare JSON number, matching
 * [TabEntryDto.amount] — the client models it as a `Double` and would reject a quoted string.
 */
data class ActivityEventDto(
    val id: GroupActivityId,
    /** The client's cursor. Pass the highest value seen back as `?since=` to get the next page. */
    val seq: Long,
    val groupId: GroupId,
    /** Display only — the feed is ordered by [seq], never by time. */
    val occurredAt: Instant,
    val actorUserId: UserId,
    val type: ActivityTypeDto,
    val tabEntryId: TabEntryId? = null,
    val entryType: EntryTypeDto? = null,
    val entryTitle: String? = null,
    val amount: BigDecimal? = null,
    val currencyCode: String? = null,
    val targetUserId: UserId? = null,
    val targetUsername: String? = null,
    val entryVersion: Int? = null,
    val changes: List<ActivityChangeDto> = emptyList(),
)
