package de.tabmates.server.user.infra.clientversion

import de.tabmates.server.user.domain.model.SemanticVersion
import de.tabmates.server.user.infra.config.ClientVersionConfig
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GitHubReleaseFeedClientTest {
    private val now: Instant = Instant.parse("2026-07-26T12:00:00Z")
    private val settled: Instant = now.minus(Duration.ofDays(3))
    private val tooRecent: Instant = now.minus(Duration.ofHours(2))

    private val client =
        GitHubReleaseFeedClient(
            config =
                ClientVersionConfig(
                    releaseFeed = ClientVersionConfig.ReleaseFeed(settleDuration = Duration.ofHours(24)),
                ),
            restClient = mockk<RestClient>(),
        )

    private fun release(
        tag: String,
        published: Instant? = settled,
        draft: Boolean = false,
        prerelease: Boolean = true,
    ) = GitHubRelease(tagName = tag, draft = draft, prerelease = prerelease, publishedAt = published)

    @Test
    fun `picks the numerically highest tag, not the first or the most recent`() {
        val releases =
            listOf(
                release("v0.0.9", published = now.minus(Duration.ofDays(1))),
                release("v0.0.22", published = now.minus(Duration.ofDays(9))),
                release("v0.0.15", published = now.minus(Duration.ofDays(2))),
            )

        assertEquals(SemanticVersion(0, 0, 22), client.selectLatest(releases, now))
    }

    /**
     * The whole reason this reads the plain listing instead of `/releases/latest`: every release in
     * the client repo is flagged `prerelease`, and that endpoint excludes them, so it 404s.
     */
    @Test
    fun `does not skip prereleases`() {
        val releases = listOf(release("v0.0.22", prerelease = true))

        assertEquals(SemanticVersion(0, 0, 22), client.selectLatest(releases, now))
    }

    @Test
    fun `skips drafts`() {
        val releases = listOf(release("v0.0.22", draft = true), release("v0.0.15"))

        assertEquals(SemanticVersion(0, 0, 15), client.selectLatest(releases, now))
    }

    @Test
    fun `skips a release that has not settled yet`() {
        val releases = listOf(release("v0.0.22", published = tooRecent), release("v0.0.15"))

        assertEquals(SemanticVersion(0, 0, 15), client.selectLatest(releases, now))
    }

    @Test
    fun `accepts the same release once it has settled`() {
        val releases = listOf(release("v0.0.22", published = tooRecent))

        val later = tooRecent.plus(Duration.ofHours(25))

        assertNull(client.selectLatest(releases, now))
        assertEquals(SemanticVersion(0, 0, 22), client.selectLatest(releases, later))
    }

    @Test
    fun `ignores tags that are not semver`() {
        val releases =
            listOf(
                release("nightly"),
                release("v1.2"),
                release("release-3"),
                release("v0.0.15"),
            )

        assertEquals(SemanticVersion(0, 0, 15), client.selectLatest(releases, now))
    }

    @Test
    fun `skips entries with no publish date`() {
        val releases = listOf(release("v0.0.22", published = null), release("v0.0.15"))

        assertEquals(SemanticVersion(0, 0, 15), client.selectLatest(releases, now))
    }

    @Test
    fun `returns null when nothing qualifies`() {
        assertNull(client.selectLatest(emptyList(), now))
        assertNull(client.selectLatest(listOf(release("nightly")), now))
        assertNull(client.selectLatest(listOf(release("v0.0.22", published = tooRecent)), now))
    }

    /**
     * Guards the snake_case binding the RestClient is configured with — `tag_name` and
     * `published_at` silently arriving as defaults would make the feed look empty forever.
     */
    @Test
    fun `binds a real GitHub payload`() {
        val mapper =
            JsonMapper
                .builder()
                .addModule(kotlinModule())
                .findAndAddModules(GitHubReleaseFeedClientTest::class.java.classLoader)
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build()

        val payload =
            """
            [
              {
                "html_url": "https://github.com/TabMates/app/releases/tag/v0.0.22",
                "tag_name": "v0.0.22",
                "draft": false,
                "prerelease": true,
                "created_at": "2026-07-26T12:18:07Z",
                "published_at": "2026-07-26T12:22:41Z",
                "assets": []
              }
            ]
            """.trimIndent()

        val releases = mapper.readValue(payload, Array<GitHubRelease>::class.java)

        assertEquals(1, releases.size)
        assertEquals("v0.0.22", releases[0].tagName)
        assertEquals(false, releases[0].draft)
        assertEquals(true, releases[0].prerelease)
        assertEquals(Instant.parse("2026-07-26T12:22:41Z"), releases[0].publishedAt)
    }
}
