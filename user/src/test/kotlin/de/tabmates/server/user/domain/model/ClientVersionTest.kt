package de.tabmates.server.user.domain.model

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SemanticVersionTest {
    @Test
    fun `parses a strict triple`() {
        assertEquals(SemanticVersion(2, 8, 1), SemanticVersion.parse("2.8.1"))
    }

    @Test
    fun `rejects pre-release and build metadata rather than guessing an ordering`() {
        assertNull(SemanticVersion.parse("2.8.1-rc1"))
        assertNull(SemanticVersion.parse("2.8.1+build7"))
    }

    @Test
    fun `rejects malformed input`() {
        listOf("", "   ", "2.8", "2.8.1.4", "a.b.c", "v2.8.1")
            .forEach { assertNull(SemanticVersion.parse(it), "expected \"$it\" to be rejected") }
        assertNull(SemanticVersion.parse(null))
    }

    @Test
    fun `rejects components long enough to overflow Int`() {
        assertNull(SemanticVersion.parse("99999.0.0"))
        assertNull(SemanticVersion.parse("2.8.99999999999"))
    }

    @Test
    fun `orders numerically, not lexically`() {
        assertTrue(SemanticVersion.parse("0.0.9")!! < SemanticVersion.parse("0.0.22")!!)
        assertTrue(SemanticVersion.parse("2.9.0")!! < SemanticVersion.parse("2.10.0")!!)
    }

    @Test
    fun `orders by major then minor then patch`() {
        val versions = listOf("1.0.0", "1.0.9", "1.2.0", "2.0.0").map { SemanticVersion.parse(it)!! }

        assertEquals(versions, versions.shuffled().sorted())
    }

    @Test
    fun `parseTag strips the leading v that git tags carry`() {
        assertEquals(SemanticVersion(0, 0, 22), SemanticVersion.parseTag("v0.0.22"))
        assertEquals(SemanticVersion(0, 0, 22), SemanticVersion.parseTag("V0.0.22"))
        assertEquals(SemanticVersion(0, 0, 22), SemanticVersion.parseTag("0.0.22"))
    }

    @Test
    fun `parseTag still rejects things that are not versions`() {
        listOf("nightly", "v1.2", "release-3", "v", "")
            .forEach { assertNull(SemanticVersion.parseTag(it), "expected \"$it\" to be rejected") }
    }

    @Test
    fun `renders without a platform`() {
        assertEquals("0.0.22", SemanticVersion(0, 0, 22).toString())
    }
}

class ClientVersionTest {
    @Test
    fun `parses the wire form`() {
        assertEquals(
            ClientVersion(ClientPlatform.ANDROID, SemanticVersion(0, 0, 22)),
            ClientVersion.parse("android/0.0.22"),
        )
    }

    @Test
    fun `parses every known platform`() {
        ClientPlatform.entries.forEach {
            assertEquals(it, ClientVersion.parse("${it.wireName}/1.0.0")?.platform)
        }
    }

    @Test
    fun `rejects an unknown platform`() {
        assertNull(ClientVersion.parse("tizen/2.8.1"))
    }

    /**
     * `ios` was rejected until the enum gained it. The client's `appUpdatePlatform` already returns
     * "ios", so the day an iOS build ships, a rejection here would 426 every request with
     * CLIENT_VERSION_INVALID — an outage nothing in config could explain.
     */
    @Test
    fun `parses ios, which the client already reports`() {
        assertEquals(ClientPlatform.IOS, ClientVersion.parse("ios/2.8.1")?.platform)
    }

    @Test
    fun `rejects malformed input`() {
        listOf("", "android", "2.8.1", "android/2.8", "android//2.8.1", "android/v2.8.1", "android/2.8.1-rc1")
            .forEach { assertNull(ClientVersion.parse(it), "expected \"$it\" to be rejected") }
        assertNull(ClientVersion.parse(null))
    }

    /**
     * The canonical form is the HMAC message every client build pipeline reproduces. If these
     * assertions ever need changing, every build token in the wild breaks at the same moment.
     */
    @Test
    fun `canonical form is stable`() {
        assertEquals("android|2.8.1", ClientVersion.parse("android/2.8.1")!!.canonical())
        assertEquals("android/2.8.1", ClientVersion.parse("android/2.8.1")!!.toString())
    }

    @Test
    fun `canonical form lowercases the platform so casing on the wire cannot change the token`() {
        assertEquals("android|2.8.1", ClientVersion.parse("ANDROID/2.8.1")!!.canonical())
    }
}
