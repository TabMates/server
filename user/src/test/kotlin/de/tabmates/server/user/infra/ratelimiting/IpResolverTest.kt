package de.tabmates.server.user.infra.ratelimiting

import de.tabmates.server.user.infra.config.NginxConfig
import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * X-Forwarded-For handling (H3). The resolver must key rate limits on the real client, which means
 * ignoring attacker-controlled leftmost hops, rejecting private/spoofed header IPs, and collapsing
 * an IPv6 client's rotatable suffix to its /64.
 */
class IpResolverTest {
    private fun resolver(
        trustedIps: List<String> = listOf("10.0.0.0/8"),
        requireProxy: Boolean = true,
    ) = IpResolver(NginxConfig(trustedIps = trustedIps, requireProxy = requireProxy))

    private fun request(
        remoteAddr: String,
        xff: String? = null,
        xRealIp: String? = null,
    ): HttpServletRequest {
        val req = mockk<HttpServletRequest>()
        every { req.remoteAddr } returns remoteAddr
        every { req.getHeader("X-Forwarded-For") } returns xff
        every { req.getHeader("X-Real-IP") } returns xRealIp
        return req
    }

    @Test
    fun `a direct untrusted connection returns its remote address when a proxy is not required`() {
        val ip =
            resolver(trustedIps = emptyList(), requireProxy = false)
                .getClientIp(request(remoteAddr = "203.0.113.9"))

        assertEquals("203.0.113.9", ip)
    }

    @Test
    fun `a direct untrusted connection is rejected when a proxy is required`() {
        assertThrows<SecurityException> {
            resolver(trustedIps = emptyList(), requireProxy = true)
                .getClientIp(request(remoteAddr = "203.0.113.9"))
        }
    }

    @Test
    fun `a spoofed leftmost XFF entry is ignored in favour of the rightmost untrusted hop`() {
        // Attacker prepends 1.2.3.4; the trusted edge appends the real peer 203.0.113.7.
        val ip =
            resolver().getClientIp(
                request(remoteAddr = "10.0.0.1", xff = "1.2.3.4, 203.0.113.7"),
            )

        assertEquals("203.0.113.7", ip)
    }

    @Test
    fun `a spoofed private XFF entry is rejected`() {
        assertThrows<SecurityException> {
            resolver().getClientIp(request(remoteAddr = "10.0.0.1", xff = "127.0.0.1"))
        }
    }

    @Test
    fun `X-Real-IP is used when there is no X-Forwarded-For`() {
        val ip =
            resolver().getClientIp(
                request(remoteAddr = "10.0.0.1", xRealIp = "198.51.100.5"),
            )

        assertEquals("198.51.100.5", ip)
    }

    @Test
    fun `an IPv6 client is bucketed to its 64 network`() {
        val ip =
            resolver().getClientIp(
                request(remoteAddr = "10.0.0.1", xff = "2001:db8:1234:5678:9abc:def0:1111:2222"),
            )

        assertTrue(ip.startsWith("2001:db8:1234:5678:"), "unexpected key: $ip")
        assertTrue(ip.endsWith("/64"), "unexpected key: $ip")
    }

    @Test
    fun `two IPv6 addresses in the same 64 collapse to the same key`() {
        val first =
            resolver().getClientIp(
                request(remoteAddr = "10.0.0.1", xff = "2001:db8:1234:5678:1:2:3:4"),
            )
        val second =
            resolver().getClientIp(
                request(remoteAddr = "10.0.0.1", xff = "2001:db8:1234:5678:aaaa:bbbb:cccc:dddd"),
            )

        assertEquals(first, second)
    }
}
