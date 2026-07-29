package de.tabmates.server.user.infra.config

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.infra.config.ClientVersionConfig.ReleaseFeed
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ClientVersionConfigTest {
    /** Every known platform, so the "enabled needs a URL for each" check passes by default. */
    private fun allUrls() =
        ClientPlatform.entries.associate {
            it.wireName to "https://example.test/${it.wireName}"
        }

    private fun config(
        enabled: Boolean = true,
        buildSecrets: String = "a-secret",
        minSupported: String = "2.0.0",
        latest: String = "3.0.0",
        releaseFeed: ReleaseFeed = ReleaseFeed(),
        updateUrls: Map<String, String> = allUrls(),
    ) = ClientVersionConfig(enabled, buildSecrets, minSupported, latest, releaseFeed, updateUrls.toMutableMap())

    @Test
    fun `a well-formed config validates`() {
        config().validate()
    }

    @Test
    fun `enabling the gate without a build secret aborts startup`() {
        val e = assertFailsWith<IllegalStateException> { config(buildSecrets = "  ").validate() }

        assertEquals(true, e.message?.contains("build-secrets"))
    }

    @Test
    fun `a disabled gate does not require a build secret`() {
        config(enabled = false, buildSecrets = "").validate()
    }

    @Test
    fun `shape is validated even when disabled, so flipping the flag cannot fail boot`() {
        assertFailsWith<IllegalStateException> {
            config(enabled = false, buildSecrets = "", minSupported = "nope").validate()
        }
    }

    @Test
    fun `an unknown platform key aborts startup`() {
        val e =
            assertFailsWith<IllegalStateException> {
                config(updateUrls = allUrls() + ("blackberry" to "https://example.test")).validate()
            }

        assertEquals(true, e.message?.contains("blackberry"))
    }

    @Test
    fun `an unparseable version aborts startup`() {
        assertFailsWith<IllegalStateException> { config(minSupported = "2.0").validate() }
        assertFailsWith<IllegalStateException> { config(latest = "latest").validate() }
    }

    /**
     * iOS has no release pipeline yet, but the client already reports `ios`. Leaving it out of the
     * URL map while the gate is on would 426 the first iOS build with nothing in config to explain
     * it, so startup refuses instead.
     */
    @Test
    fun `a platform missing its update url aborts startup when enabled`() {
        val e =
            assertFailsWith<IllegalStateException> {
                config(updateUrls = allUrls() - ClientPlatform.IOS.wireName).validate()
            }

        assertEquals(true, e.message?.contains("ios"))
    }

    @Test
    fun `a blank update url counts as missing`() {
        assertFailsWith<IllegalStateException> {
            config(updateUrls = allUrls() + (ClientPlatform.ANDROID.wireName to "   ")).validate()
        }
    }

    @Test
    fun `a disabled gate tolerates missing update urls`() {
        config(enabled = false, buildSecrets = "", updateUrls = emptyMap()).validate()
    }

    @Test
    fun `enabling the release feed without a url aborts startup`() {
        assertFailsWith<IllegalStateException> {
            config(releaseFeed = ReleaseFeed(enabled = true, url = "")).validate()
        }
    }

    /**
     * `latest` is normally learned at runtime, so a seed below min-supported is the normal state on
     * a fresh deploy. Hard-failing here would make the app unbootable in exactly that case.
     */
    @Test
    fun `min-supported above the seeded latest warns rather than aborting startup`() {
        config(minSupported = "2.0.0", latest = "0.0.0").validate()
    }

    @Test
    fun `update urls resolve per platform, blanks reading as absent`() {
        val cfg = config(updateUrls = mapOf("android" to "https://play.example/app", "web" to "  "))

        assertEquals("https://play.example/app", cfg.updateUrlFor(ClientPlatform.ANDROID))
        assertNull(cfg.updateUrlFor(ClientPlatform.WEB))
        assertNull(cfg.updateUrlFor(ClientPlatform.IOS))
    }

    @Test
    fun `build secrets are split, trimmed and stripped of blanks`() {
        assertEquals(listOf("one", "two"), config(buildSecrets = " one , ,two ").buildSecretList())
        assertEquals(emptyList(), config(buildSecrets = " , ").buildSecretList())
    }
}
