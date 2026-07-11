package de.tabmates.server.groups.api.websocket

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

@Configuration
@EnableWebSocket
open class WebSocketConfig(
    private val handler: TabGroupWebSocketHandler,
    // Comma-separated list; the browser sends the page origin on the handshake, so every
    // origin the web app is served from (e.g. the local dev server) must be listed.
    @param:Value("\${tabmates.web-socket.allowed-origin}")
    private val allowedOrigin: String,
) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry
            .addHandler(handler, "/ws/group")
            .setAllowedOrigins(
                *allowedOrigin
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toTypedArray(),
            )
    }
}
