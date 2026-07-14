package de.tabmates.server.notification.api.websocket

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

@Configuration
@EnableWebSocket
open class NotificationWebSocketConfig(
    private val handler: NotificationStreamHandler,
    // Same comma-separated origin list the tabgroup WebSocket uses.
    @param:Value("\${tabmates.web-socket.allowed-origin}")
    private val allowedOrigin: String,
) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry
            .addHandler(handler, "/api/notifications/stream")
            .setAllowedOrigins(
                *allowedOrigin
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toTypedArray(),
            )
    }
}
