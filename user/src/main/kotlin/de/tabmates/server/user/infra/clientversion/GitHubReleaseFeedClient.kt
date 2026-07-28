package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.clientversion.ReleaseFeedRestClientConfig.Companion.RELEASE_FEED_REST_CLIENT
import de.tabmates.server.user.infra.config.ClientVersionConfig
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Instant

/** One entry of GitHub's releases listing; only the fields this needs are bound. */
data class GitHubRelease(
    var tagName: String = "",
    var draft: Boolean = false,
    var prerelease: Boolean = false,
    var publishedAt: Instant? = null,
)

/** Reads the newest settled release tag from a GitHub releases listing. */
fun interface ReleaseFeedClient {
    fun fetchLatest(now: Instant): SemanticVersion?
}

@Component
class GitHubReleaseFeedClient(
    private val config: ClientVersionConfig,
    @param:Qualifier(RELEASE_FEED_REST_CLIENT) private val restClient: RestClient,
) : ReleaseFeedClient {
    private val logger = LoggerFactory.getLogger(GitHubReleaseFeedClient::class.java)

    /**
     * Highest tag that has settled, or null if nothing qualifies.
     *
     * Uses the plain listing rather than `/releases/latest`, which **404s on this repo**: every
     * release there is flagged `prerelease`, and that endpoint excludes prereleases and drafts.
     * Building on it would silently never resolve a version while looking healthy.
     *
     * For the same reason `prerelease` is deliberately *not* filtered here — doing so would match
     * nothing today. Drafts are skipped because they are not published to anyone.
     */
    override fun fetchLatest(now: Instant): SemanticVersion? {
        val releases =
            restClient
                .get()
                .uri("${config.releaseFeed.url}?per_page=$PAGE_SIZE")
                .retrieve()
                .body(Array<GitHubRelease>::class.java)
                ?: return null

        return selectLatest(releases.toList(), now)
    }

    /** Selection rules, split out from transport so they can be tested without HTTP. */
    fun selectLatest(
        releases: List<GitHubRelease>,
        now: Instant,
    ): SemanticVersion? {
        val settledBefore = now.minus(config.releaseFeed.settleDuration)

        val latest =
            releases
                .asSequence()
                .filterNot { it.draft }
                // A tag exists the moment CI cuts it, but Play Store review and staged rollout mean
                // users cannot install it yet. Let it settle before advertising it.
                .filter { it.publishedAt?.isBefore(settledBefore) == true }
                .mapNotNull { SemanticVersion.parseTag(it.tagName) }
                .maxOrNull()

        if (latest == null) {
            logger.debug(
                "Release feed returned {} entries but none had settled past {}",
                releases.size,
                settledBefore,
            )
        }
        return latest
    }

    companion object {
        private const val PAGE_SIZE = 30
    }
}
