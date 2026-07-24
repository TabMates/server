package de.tabmates.server.user.api.config

import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component

/**
 * Single source of truth for "is this a browser request from one of our own web origins?".
 *
 * Reuses the CORS allow-list (`tabmates.cors.allowed-origins`) — the hosted web app's origin is
 * exactly the one that also needs CORS. Browsers set the `Origin` header truthfully and page JS
 * cannot override it, so it reliably tells web traffic apart from native clients (which send no
 * `Origin`). It is NOT a hard boundary — a non-browser client can spoof any `Origin` — so it is
 * only used to relax the static API key for the web (where the key was never secret anyway) and to
 * scope the Turnstile bot-check to browser traffic.
 */
@Component
class AllowedWebOrigins(
    @Value("\${tabmates.cors.allowed-origins:}") rawOrigins: String,
) {
    private val allowedOrigins: Set<String> =
        rawOrigins
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun matches(request: HttpServletRequest): Boolean {
        val origin = request.getHeader(HttpHeaders.ORIGIN) ?: return false
        return origin in allowedOrigins
    }
}
