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
    ERROR,
}

data class IncomingWebSocketMessage(
    val type: IncomingWebSocketMessageType,
    val payload: String,
)

data class OutgoingWebSocketMessage(
    val type: OutgoingWebSocketMessageType,
    val payload: String,
)
