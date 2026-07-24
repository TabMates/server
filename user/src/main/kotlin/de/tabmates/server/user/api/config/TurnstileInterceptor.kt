package de.tabmates.server.user.api.config

import de.tabmates.server.user.domain.exception.TurnstileVerificationException
import de.tabmates.server.user.infra.botprotection.TurnstileVerifier
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor

@Component
class TurnstileInterceptor(
    private val turnstileVerifier: TurnstileVerifier,
    private val allowedWebOrigins: AllowedWebOrigins,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler is HandlerMethod && handler.getMethodAnnotation(TurnstileProtected::class.java) != null) {
            try {
                turnstileVerifier.verify(
                    isWebRequest = allowedWebOrigins.matches(request),
                    token = request.getHeader(TURNSTILE_TOKEN_HEADER),
                )
            } catch (e: TurnstileVerificationException) {
                response.status = HttpStatus.FORBIDDEN.value()
                response.contentType = MediaType.APPLICATION_JSON_VALUE
                response.writer.write("""{"code":"TURNSTILE_VERIFICATION_FAILED","message":"${e.message}"}""")
                return false
            }
        }

        return super.preHandle(request, response, handler)
    }

    companion object {
        private const val TURNSTILE_TOKEN_HEADER = "cf-turnstile-response"
    }
}
