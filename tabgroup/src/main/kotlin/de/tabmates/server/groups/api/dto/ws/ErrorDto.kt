package de.tabmates.server.groups.api.dto.ws

data class ErrorDto(
    val code: String,
    val message: String,
    /**
     * Whether re-sending the same write could succeed. The server owns this call so the client
     * does not have to hardcode the [code] list to decide between keeping a pending write and
     * parking it: `INTERNAL_ERROR` and `RATE_LIMITED` are retryable, every validation or
     * authorization verdict is not.
     */
    val retryable: Boolean,
)
