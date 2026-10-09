package de.tabmates.server.groups.api.dto.ws

enum class IncomingWebSocketMessageType {
    NEW_TAB_ENTRY,
    UPDATED_TAB_ENTRY,
}

enum class OutgoingWebSocketMessageType {
    NEW_TAB_ENTRY,
    UPDATED_TAB_ENTRY,
    TAB_ENTRY_DELETED,
    GROUP_METADATA_CHANGED,

    /**
     * One `ActivityEventDto` — the same shape `GET /api/activity` returns, so the client keeps its
     * activity mirror up to date live without a second mapper or a re-poll.
     */
    ACTIVITY_EVENT,

    /**
     * One `RemovedFromGroupDto`, unicast to the user another member just removed.
     *
     * They cannot learn this from [GROUP_METADATA_CHANGED] like everyone else: that frame is a
     * group broadcast, and by the time it goes out the removed user is no longer routed to the
     * group. This is the one membership change the affected party has to be told about directly.
     */
    REMOVED_FROM_GROUP,

    /**
     * One `RecurringSeriesDto` — the canonical schedule, the same shape `/api/sync` and the REST
     * endpoints return, so the client applies it through the mapper it already has.
     *
     * Never carries a `requestId`: schedules are managed over REST, so there is no socket request to
     * answer. Sent to the whole group, the editor included, because a schedule governs what every
     * member's screen projects and not only the screen it was changed from.
     */
    RECURRING_SERIES_CHANGED,
    ERROR,

    /**
     * Positive acknowledgement of one inbound write, unicast to the originating session only.
     *
     * Payload is the canonical `TabEntryDto`, the same shape [NEW_TAB_ENTRY] carries, so the
     * client applies the server's ids and clears its outbox row from a single frame. Always sent
     * *after* the group broadcast, so a client that drops its pending write on the ack has already
     * applied the entity.
     */
    ACK,
}

data class IncomingWebSocketMessage(
    val type: IncomingWebSocketMessageType,
    val payload: String,
    /**
     * Client-generated correlation id, **required**. Every write is acknowledged with
     * [OutgoingWebSocketMessageType.ACK] carrying this id, and any error raised while handling the
     * write echoes it back, so the client can attribute the verdict to the pending write that
     * caused it and hold that write until it has one. An envelope without it fails to deserialize
     * and is answered with `INVALID_JSON`.
     */
    val requestId: String,
)

data class OutgoingWebSocketMessage(
    val type: OutgoingWebSocketMessageType,
    val payload: String,
    /**
     * Set on frames that answer one specific request ([OutgoingWebSocketMessageType.ACK] and the
     * errors raised while handling it). Null on broadcasts and on the two errors raised before the
     * envelope is parsed, which have no request to point at.
     */
    val requestId: String? = null,
)
