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
        val path = request.requestURI
        if (SKIP_PATHS.any { path.startsWith(it) }) {
            filterChain.doFilter(request, response)
            return
        }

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
