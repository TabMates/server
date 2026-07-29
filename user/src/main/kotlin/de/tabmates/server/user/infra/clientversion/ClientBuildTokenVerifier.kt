package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.ClientVersion
import de.tabmates.server.user.infra.config.ClientVersionConfig
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Verifies the per-release build token a native client sends alongside its version.
 *
 * The token is `base64url(HMAC-SHA256(secret, "<platform>|<major>.<minor>.<patch>"))`, injected
 * into the artifact by CI and never present in source. Because it is bound to the version it was
 * minted for, a client cannot reuse an old build's token to claim a newer version — it raises the
 * bar from "send any string" to "possess a real release artifact for the version you claim".
 *
 * It does not make the version claim unforgeable: anyone holding a current release can extract its
 * token. Rotating the secret is the response to that.
 */
@Component
class ClientBuildTokenVerifier(
    private val config: ClientVersionConfig,
) {
    private val secretKeys: List<SecretKeySpec> by lazy {
        config.buildSecretList().map { SecretKeySpec(it.toByteArray(Charsets.UTF_8), HMAC_ALGORITHM) }
    }

    fun verify(
        version: ClientVersion,
        token: String?,
    ): Boolean {
        if (token.isNullOrBlank()) return false
        val provided = decode(token) ?: return false
        val message = version.canonical().toByteArray(Charsets.UTF_8)

        // `MessageDigest.isEqual` rather than `==`: a short-circuiting compare on the encoded
        // strings leaks a byte-at-a-time oracle. Every accepted secret is evaluated with the
        // non-short-circuiting `or` so that which secret matched does not show up in the timing.
        var matched = false
        for (key in secretKeys) {
            val expected = Mac.getInstance(HMAC_ALGORITHM).apply { init(key) }.doFinal(message)
            matched = MessageDigest.isEqual(expected, provided) or matched
        }
        return matched
    }

    /**
     * Accepts base64url, and tolerates standard base64 by normalising the two differing characters
     * — a client pipeline reaching for the wrong encoder is a likely and very confusing failure.
     * Padding is optional either way.
     */
    private fun decode(token: String): ByteArray? =
        try {
            Base64.getUrlDecoder().decode(
                token.trim().replace('+', '-').replace('/', '_'),
            )
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA256"
    }
}
