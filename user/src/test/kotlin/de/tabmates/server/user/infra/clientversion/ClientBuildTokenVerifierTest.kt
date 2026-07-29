package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.domain.model.ClientVersion
import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.config.ClientVersionConfig
import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The token is bound to the exact version it was minted for, which is what stops an old build's
 * token from being replayed to claim a newer one.
 */
class ClientBuildTokenVerifierTest {
    private val current = "current-secret"
    private val previous = "previous-secret"

    private val verifier =
        ClientBuildTokenVerifier(
            ClientVersionConfig(buildSecrets = "$current, $previous"),
        )

    private val version = ClientVersion(ClientPlatform.ANDROID, SemanticVersion(2, 8, 1))

    private fun mint(
        canonical: String,
        secret: String,
        encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding(),
    ): String {
        val mac =
            Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            }
        return encoder.encodeToString(mac.doFinal(canonical.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `accepts a token minted with the current secret`() {
        assertTrue(verifier.verify(version, mint(version.canonical(), current)))
    }

    /**
     * The cross-repo contract, pinned as a literal.
     *
     * This token was produced by the exact shell the client's release workflow runs:
     *
     * ```
     * printf 'desktop|0.1.0' \
     *   | openssl dgst -sha256 -hmac dev-client-secret -binary \
     *   | basenc --base64url | tr -d '='
     * ```
     *
     * Every other test here mints with the same Java code the verifier uses, so they would all
     * still pass if the canonical string, the secret encoding or the base64 alphabet drifted apart
     * from what CI actually produces. This one would not — and a drift there 426s every client at
     * once, including the ones that can no longer be updated.
     */
    @Test
    fun `accepts the token the client release pipeline actually mints`() {
        val devVerifier = ClientBuildTokenVerifier(ClientVersionConfig(buildSecrets = "dev-client-secret"))
        val desktop = ClientVersion(ClientPlatform.DESKTOP, SemanticVersion(0, 1, 0))

        assertEquals("desktop|0.1.0", desktop.canonical())
        assertTrue(devVerifier.verify(desktop, "kgf0cldnz-RYwq1Srhq9pS4J6mFXPYec5wyzGfIAOSE"))
    }

    @Test
    fun `accepts a token minted with a previous secret so rotation is not a flag day`() {
        assertTrue(verifier.verify(version, mint(version.canonical(), previous)))
    }

    @Test
    fun `rejects a token minted for a different version`() {
        val otherVersion = ClientVersion(ClientPlatform.ANDROID, SemanticVersion(2, 7, 0))

        assertFalse(verifier.verify(version, mint(otherVersion.canonical(), current)))
    }

    @Test
    fun `rejects a token minted for a different platform`() {
        val sameVersionOtherPlatform = ClientVersion(ClientPlatform.DESKTOP, SemanticVersion(2, 8, 1))

        assertFalse(verifier.verify(version, mint(sameVersionOtherPlatform.canonical(), current)))
    }

    @Test
    fun `rejects a token minted with an unknown secret`() {
        assertFalse(verifier.verify(version, mint(version.canonical(), "rotated-out-secret")))
    }

    @Test
    fun `rejects missing, blank and malformed tokens`() {
        assertFalse(verifier.verify(version, null))
        assertFalse(verifier.verify(version, ""))
        assertFalse(verifier.verify(version, "   "))
        assertFalse(verifier.verify(version, "not base64 !!"))
    }

    @Test
    fun `tolerates padded and standard-alphabet base64 so a client encoder choice is not a silent failure`() {
        assertTrue(verifier.verify(version, mint(version.canonical(), current, Base64.getUrlEncoder())))
        assertTrue(verifier.verify(version, mint(version.canonical(), current, Base64.getEncoder())))
    }

    @Test
    fun `verifies nothing when no secrets are configured`() {
        val empty = ClientBuildTokenVerifier(ClientVersionConfig(buildSecrets = ""))

        assertFalse(empty.verify(version, mint(version.canonical(), current)))
    }
}
