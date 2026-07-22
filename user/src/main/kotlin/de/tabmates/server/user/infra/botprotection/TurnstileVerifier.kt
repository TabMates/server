package de.tabmates.server.user.infra.botprotection

import de.tabmates.server.user.domain.exception.TurnstileVerificationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Decides whether a request clears the Turnstile bot-check. Native clients authenticate with the
 * static API key and are exempt; the challenge only applies to browser (web) traffic, which no
 * longer sends that key. Fails closed: if the siteverify call errors, the request is rejected.
 */
@Component
class TurnstileVerifier(
    private val config: TurnstileConfig,
    private val client: TurnstileClient,
) {
    private val logger = LoggerFactory.getLogger(TurnstileVerifier::class.java)

    fun verify(
        isWebRequest: Boolean,
        token: String?,
    ) {
        if (!config.enabled) return
        if (!isWebRequest) return

        if (token.isNullOrBlank()) {
            throw TurnstileVerificationException("Missing Turnstile token")
        }

        val human =
            try {
                client.isHuman(token)
            } catch (e: Exception) {
                logger.warn("Turnstile siteverify call failed; rejecting request", e)
                false
            }

        if (!human) {
            throw TurnstileVerificationException("Turnstile verification failed")
        }
    }
}
