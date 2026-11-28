package de.tabmates.server.user.infra.config

import de.tabmates.server.user.domain.model.ClientPlatform
import de.tabmates.server.user.domain.model.SemanticVersion
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * Baseline client-version policy.
 *
 * `min-supported` is the hard floor and is **always** operator-set: it is the only value here that
 * can 426 a user, so nothing learned from the network is ever allowed to move it. `latest` is the
 * opposite — purely informational, normally learned from the release feed, with the value here
 * acting as a seed and fallback.
 *
 * Both are single global values because the clients are one Kotlin Multiplatform monorepo with one
 * `APP_VERSION` and one tag stream: Android, web, desktop and iOS all ship the same number. Only
 * `update-urls` stays per platform, because a Play Store listing, a GitHub release page and the web
 * app are genuinely different destinations.
 *
 * `build-secrets` is a comma-separated accept-list, newest first. The secret is used verbatim as
 * the HMAC key (UTF-8 bytes, no base64 decoding) so that server and every client build pipeline
 * agree without a second encoding convention to get wrong. It is a CI secret, never shipped: the
 * client build bakes in only the resulting token. Rotate by prepending the new secret, shipping
 * builds signed with it, then dropping the old entry; collapsing the list to a single new secret is
 * the nuclear option that invalidates every existing build at once.
 */
@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "tabmates.client-version")
data class ClientVersionConfig(
    var enabled: Boolean = false,
    var buildSecrets: String = "",
    var minSupported: String = "0.0.0",
    var latest: String = "0.0.0",
    var releaseFeed: ReleaseFeed = ReleaseFeed(),
    var updateUrls: MutableMap<String, String> = mutableMapOf(),
) {
    /**
     * Where the advertised `latest` is learned from. One release stream covers every client, since
     * the clients are a Kotlin Multiplatform monorepo tagged `vX.Y.Z`.
     */
    data class ReleaseFeed(
        var enabled: Boolean = false,
        var url: String = "https://api.github.com/repos/TabMates/app/releases",
        var token: String = "",
        var settleDuration: Duration = Duration.ofHours(4),
        // Bound so the property is documented and validated, but read here by nobody:
        // `ClientVersionPolicyStore`'s `@Scheduled` resolves the property string directly, because
        // an annotation attribute cannot read a bean field. Changing this type or default without
        // changing that annotation would silently diverge.
        var pollInterval: Duration = Duration.ofMinutes(30),
    )

    fun buildSecretList(): List<String> =
        buildSecrets
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** Where to send a blocked or out-of-date client of this platform. Null when unconfigured. */
    fun updateUrlFor(platform: ClientPlatform): String? = updateUrls[platform.wireName]?.takeIf { it.isNotBlank() }

    /**
     * Fail fast rather than discover a broken gate at request time. The shape checks run even when
     * the gate is disabled, so flipping `enabled` in production cannot abort startup on a typo that
     * has been sitting in config for weeks.
     */
    @PostConstruct
    fun validate() {
        val logger = LoggerFactory.getLogger(ClientVersionConfig::class.java)

        if (enabled && buildSecretList().isEmpty()) {
            throw IllegalStateException(
                "tabmates.client-version.enabled is true but tabmates.client-version.build-secrets " +
                    "is blank — no native client could ever be verified. Set " +
                    "TABMATES_CLIENT_BUILD_SECRETS or disable the gate explicitly.",
            )
        }

        val floor =
            SemanticVersion.parse(minSupported)
                ?: throw IllegalStateException(
                    "tabmates.client-version.min-supported is \"$minSupported\", which is not a " +
                        "MAJOR.MINOR.PATCH version. Pre-release suffixes are not supported.",
                )

        val seedLatest =
            SemanticVersion.parse(latest)
                ?: throw IllegalStateException(
                    "tabmates.client-version.latest is \"$latest\", which is not a MAJOR.MINOR.PATCH " +
                        "version. Pre-release suffixes are not supported.",
                )

        if (releaseFeed.enabled && releaseFeed.url.isBlank()) {
            throw IllegalStateException(
                "tabmates.client-version.release-feed.enabled is true but its url is blank.",
            )
        }

        updateUrls.keys.forEach { key ->
            ClientPlatform.fromWireName(key)
                ?: throw IllegalStateException(
                    "tabmates.client-version.update-urls.$key is not a known platform " +
                        "(${ClientPlatform.entries.joinToString { it.wireName }}).",
                )
        }

        if (enabled) {
            val missing = ClientPlatform.entries.filter { updateUrlFor(it) == null }
            if (missing.isNotEmpty()) {
                throw IllegalStateException(
                    "tabmates.client-version.update-urls has no entry for " +
                        "${missing.joinToString { it.wireName }} — a blocked client of that platform " +
                        "would show an update dialog with nothing to open.",
                )
            }
        }

        // A warning, not a failure: `latest` is normally learned at runtime, so the seed here is
        // legitimately below min-supported on a fresh deploy. Hard-failing would make the app
        // unbootable in exactly the normal case.
        if (floor > seedLatest) {
            logger.warn(
                "tabmates.client-version.min-supported ({}) is above the seeded latest ({}). Every " +
                    "client will be blocked until the release feed learns a higher version.",
                floor,
                seedLatest,
            )
        }
    }
}
