package de.tabmates.server.groups.api.dto

/**
 * One page of the activity feed. The client loops, feeding [nextCursor] back as `?since=`, until
 * [hasMore] is false — at which point its local mirror of the log is complete.
 */
data class ActivityFeedResponseDto(
    /** Ascending by `seq`. */
    val events: List<ActivityEventDto>,
    /** The highest `seq` in this page, or null when [events] is empty (nothing to advance past). */
    val nextCursor: Long?,
    val hasMore: Boolean,
)
