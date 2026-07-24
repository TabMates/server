package de.tabmates.server.user.infra.botprotection

import de.tabmates.server.user.domain.exception.TurnstileVerificationException
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

/**
 * Gating rules: the challenge is skipped when disabled or for native (non-web) requests; web
 * requests must present a token that Cloudflare confirms. A failing siteverify call fails closed.
 */
class TurnstileVerifierTest {
    private val client = mockk<TurnstileClient>()

    private fun verifier(
        enabled: Boolean,
        secret: String = "secret",
    ) = TurnstileVerifier(
        config = TurnstileConfig(enabled = enabled, secret = secret),
        client = client,
    )

    @Test
    fun `disabled config never verifies`() {
        verifier(enabled = false).verify(isWebRequest = true, token = null)
    }

    @Test
    fun `native request is exempt even without a token`() {
        verifier(enabled = true).verify(isWebRequest = false, token = null)
    }

    @Test
    fun `web request without a token is rejected`() {
        assertFailsWith<TurnstileVerificationException> {
            verifier(enabled = true).verify(isWebRequest = true, token = null)
        }
    }

    @Test
    fun `web request with a token Cloudflare rejects is rejected`() {
        every { client.isHuman("token") } returns false

        assertFailsWith<TurnstileVerificationException> {
            verifier(enabled = true).verify(isWebRequest = true, token = "token")
        }
    }

    @Test
    fun `web request with a token Cloudflare accepts passes`() {
        every { client.isHuman("token") } returns true

        verifier(enabled = true).verify(isWebRequest = true, token = "token")
    }

    @Test
    fun `siteverify failure fails closed`() {
        every { client.isHuman("token") } throws RuntimeException("network down")

        assertFailsWith<TurnstileVerificationException> {
            verifier(enabled = true).verify(isWebRequest = true, token = "token")
        }
    }
}
