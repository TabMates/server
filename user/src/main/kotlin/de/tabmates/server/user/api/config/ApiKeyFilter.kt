package de.tabmates.server.user.api.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
class ApiKeyFilter(
    @param:Value("\${tabmates.api-key}") private val apiKey: String,
) : OncePerRequestFilter() {
    companion object {
        private const val API_KEY_HEADER = "x-api-key"
        private const val WS_HANDSHAKE_PATH = "/ws/group"
        private val SKIP_PATHS =
            setOf(
                "/actuator/health",
                "/v3/api-docs",
                "/swagger-ui",
                "/api/auth/verify",
            )
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        // CORS preflight requests carry Access-Control-Request-Method and never the API key
        // header; let them through so Spring Security's CorsFilter can answer them. The
        // actual request that follows is still key-checked. Gate on the preflight header so
        // only genuine preflights bypass the key, not every OPTIONS request.
        if (request.method.equals("OPTIONS", ignoreCase = true) &&
            request.getHeader("Access-Control-Request-Method") != null
        ) {
            filterChain.doFilter(request, response)
            return
        }

        val path = request.requestURI
        if (SKIP_PATHS.any { path.startsWith(it) }) {
            filterChain.doFilter(request, response)
            return
        }

        // Browsers cannot set headers on a WebSocket handshake, so the key may arrive as a
        // query parameter there; every other route requires the header.
        val providedKey =
            request.getHeader(API_KEY_HEADER)
                ?: request.takeIf { it.requestURI == WS_HANDSHAKE_PATH }?.getParameter("api_key")
        if (providedKey.isNullOrBlank() || providedKey != apiKey) {
            response.status = HttpStatus.UNAUTHORIZED.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write("""{"code":"INVALID_API_KEY","message":"Missing or invalid API key"}""")
            return
        }

        filterChain.doFilter(request, response)
    }
}
