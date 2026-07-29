package de.tabmates.server.user.domain.model

/**
 * Client platforms that declare a version on every request.
 *
 * Deliberately *not* the `Platform` enum from the notification module: feature modules never depend
 * on each other, and that enum describes where an FCM device token was registered — a different
 * concern that merely shares value names. The duplication is intentional.
 */
enum class ClientPlatform {
    ANDROID,
    WEB,
    DESKTOP,
    IOS,
    ;

    /** Lowercase wire form, e.g. `android`. Also the first field of the build-token message. */
    val wireName: String get() = name.lowercase()

    companion object {
        fun fromWireName(raw: String?): ClientPlatform? =
            entries.firstOrNull { it.wireName == raw?.trim()?.lowercase() }
    }
}

/**
 * A `major.minor.patch` triple with no platform attached.
 *
 * Split out from [ClientVersion] because the advertised `latest` is a single global value learned
 * from one release stream and has no platform of its own, while a client's declared version always
 * does.
 *
 * Ordering is numeric — a string compare would sort `0.0.22` before `0.0.9` and advertise the wrong
 * release.
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemanticVersion> {
    override fun compareTo(other: SemanticVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        val ZERO = SemanticVersion(0, 0, 0)

        // Four digits per component is far more than any real release needs and stops a hostile
        // header from overflowing Int during parse.
        private val SEMVER = Regex("""^(\d{1,4})\.(\d{1,4})\.(\d{1,4})$""")

        /**
         * Strict `major.minor.patch`. Pre-release and build metadata are unsupported on purpose:
         * `2.8.1-rc1` is rejected rather than given some arbitrary ordering.
         */
        fun parse(raw: String?): SemanticVersion? {
            val match = SEMVER.matchEntire(raw?.trim().orEmpty()) ?: return null
            val (major, minor, patch) = match.destructured
            return SemanticVersion(major.toInt(), minor.toInt(), patch.toInt())
        }

        /**
         * Same, but tolerates the leading `v` that git tags carry (`v0.0.22`). Used only when
         * reading the release feed — config and the wire format stay strict.
         */
        fun parseTag(raw: String?): SemanticVersion? = parse(raw?.trim()?.removePrefix("v")?.removePrefix("V"))
    }
}

/**
 * A client's self-declared version, as sent in the `X-Client-Version` header (`android/0.0.22`).
 */
data class ClientVersion(
    val platform: ClientPlatform,
    val version: SemanticVersion,
) {
    /**
     * The exact string the build token is an HMAC over, e.g. `android|0.0.22`.
     *
     * Every client build pipeline has to reproduce this byte for byte. Changing the separator, the
     * casing, or the padding of the components invalidates every release token in the wild at once.
     */
    fun canonical(): String = "${platform.wireName}|$version"

    override fun toString(): String = "${platform.wireName}/$version"

    companion object {
        private val WIRE_FORM = Regex("""^([A-Za-z]{3,8})/(\d{1,4}\.\d{1,4}\.\d{1,4})$""")

        /** Parses the wire form `platform/major.minor.patch`. Returns null on anything else. */
        fun parse(raw: String?): ClientVersion? {
            val match = WIRE_FORM.matchEntire(raw?.trim().orEmpty()) ?: return null
            val (platformName, version) = match.destructured
            val platform = ClientPlatform.fromWireName(platformName) ?: return null
            val semantic = SemanticVersion.parse(version) ?: return null
            return ClientVersion(platform, semantic)
        }
    }
}
