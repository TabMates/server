package de.tabmates.server.user.api.config

import de.tabmates.server.common.service.JwtService
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
class JwtAuthFilter(
    private val jwtService: JwtService,
) : OncePerRequestFilter() {
    companion object {
        private val WS_HANDSHAKE_PATHS = setOf("/ws/group", "/api/notifications/stream")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        // Browsers cannot set headers on a WebSocket handshake, so the token may arrive as a
        // query parameter there; every other route requires the header.
        val authHeader =
            request.getHeader(HttpHeaders.AUTHORIZATION)
                ?: request
                    .takeIf { it.requestURI in WS_HANDSHAKE_PATHS }
                    ?.getParameter("access_token")
                    ?.let { "Bearer $it" }
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            if (jwtService.validateAccessToken(authHeader)) {
                val userId = jwtService.getUserIdFromToken(authHeader)
                val auth =
                    UsernamePasswordAuthenticationToken(
                        userId,
                        null,
                        emptyList(),
                    )
                SecurityContextHolder.getContext().authentication = auth
            }
        }
        filterChain.doFilter(request, response)
    }
}
