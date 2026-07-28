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
    private val allowedWebOrigins: AllowedWebOrigins,
) : OncePerRequestFilter() {
    companion object {
        private const val API_KEY_HEADER = "x-api-key"
        private val SKIP_PATHS =
            setOf(
                "/actuator/health",
                // Same reasoning as `SecurityConfig`: unreachable unless actuator exposure is
                // opted into, and it is what the client-version rollout is watched through.
                "/actuator/metrics",
                "/v3/api-docs",
                "/swagger-ui",
                // Listed separately: the matcher below is exact-or-`/`-prefixed, so `/swagger-ui`
                // does not cover the `.html` entry point springdoc also serves.
                "/swagger-ui.html",
                "/api/auth/verify",
                // A client blocked by the version gate must be able to read the policy that tells
                // it how to fix itself, and it may not have a valid key to hand.
                "/api/app-version",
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

        // Browser (web) clients from one of our own origins no longer send the static API key:
        // it was never secret in a browser bundle (readable in DevTools, replayable). The CORS
        // allow-list gates them and a Turnstile challenge protects abuse-prone endpoints. Native
        // clients (no Origin header) still authenticate with the key.
        if (allowedWebOrigins.matches(request)) {
            filterChain.doFilter(request, response)
            return
        }

        // Exact match, or prefix followed by `/`, matching `ClientVersionFilter.isSkipped`. A bare
        // `startsWith` would hand the key exemption to `/api/app-versions` or `/api/auth/verify-x`
        // as well.
        val path = request.requestURI
        if (SKIP_PATHS.any { path == it || path.startsWith("$it/") }) {
            filterChain.doFilter(request, response)
            return
        }

        // Native clients send the key as a header. Browsers no longer send it at all (they hit the
        // allowed-origin skip above), so the earlier WebSocket handshake query-parameter fallback
        // is gone.
        val providedKey = request.getHeader(API_KEY_HEADER)
        if (providedKey.isNullOrBlank() || providedKey != apiKey) {
            response.status = HttpStatus.UNAUTHORIZED.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write("""{"code":"INVALID_API_KEY","message":"Missing or invalid API key"}""")
            return
        }

        filterChain.doFilter(request, response)
    }
}
