package de.tabmates.server.user.api.config

import de.tabmates.server.user.domain.exception.RateLimitException
import de.tabmates.server.user.infra.ratelimiting.IpRateLimiter
import de.tabmates.server.user.infra.ratelimiting.IpResolver
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import java.time.Duration

@Component
class IpRateLimitInterceptor(
    private val ipRateLimiter: IpRateLimiter,
    private val ipResolver: IpResolver,
    @param:Value("\${tabmates.rate-limit.ip.apply-limit}")
    private val applyLimit: Boolean,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler is HandlerMethod && applyLimit) {
            val annotation = handler.getMethodAnnotation(IpRateLimit::class.java)
            if (annotation != null) {
                val clientIp = ipResolver.getClientIp(request)

                return try {
                    ipRateLimiter.withRateLimit(
                        bucket = bucketFor(clientIp, handler),
                        resetsIn = Duration.of(annotation.duration, annotation.unit.toChronoUnit()),
                        maxRequestsPerIp = annotation.requests,
                        action = { true },
                    )
                } catch (e: RateLimitException) {
                    response.sendError(429)
                    false
                }
            }
        }

        return super.preHandle(request, response, handler)
    }

    /**
     * One bucket per (caller, endpoint). Every [IpRateLimit] used to share a single `ip:<addr>`
     * counter, which made the per-route numbers meaningless and was actively dangerous: the Lua
     * sets the key's TTL only when it is created and never extends it, so the *window* belonged to
     * whichever endpoint happened to be called first while the *limit* came from the endpoint being
     * called now. One `register-anonymous` (`unit = DAYS`) pinned a 24-hour window on the shared
     * key, and `/api/auth/refresh` — 10/hour, against 10-minute access tokens — then ran out of
     * budget for the rest of the day and could not reset. Behind NAT that logged out every user on
     * the address at once, with `login` rate-limited too, so there was no way back in.
     *
     * Keyed on the handler method rather than the request URI on purpose: a URI is caller-controlled,
     * so `/api/auth/login/`, `//api/auth/login` and case variants would each mint a fresh bucket and
     * defeat the limit. [HandlerMethod.getBeanType] resolves through proxies, so this is stable
     * across restarts and deployments.
     */
    private fun bucketFor(
        clientIp: String,
        handler: HandlerMethod,
    ): String = "$clientIp:${handler.beanType.name}#${handler.method.name}"
}
