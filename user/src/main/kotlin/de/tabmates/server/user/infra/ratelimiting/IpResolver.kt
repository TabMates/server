package de.tabmates.server.user.infra.ratelimiting

import de.tabmates.server.user.infra.config.NginxConfig
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.security.web.util.matcher.IpAddressMatcher
import org.springframework.stereotype.Component
import java.lang.Exception
import java.net.Inet6Address
import java.net.InetAddress

@Component
class IpResolver(
    private val nginxConfig: NginxConfig,
) {
    private val logger = LoggerFactory.getLogger(IpResolver::class.java)

    private val trustedMatchers: List<IpAddressMatcher> =
        nginxConfig
            .trustedIps
            .filter { it.isNotBlank() }
            .map { proxy ->
                val cidr =
                    when {
                        proxy.contains("/") -> proxy
                        proxy.contains(":") -> "$proxy/128"
                        else -> "$proxy/32"
                    }
                IpAddressMatcher(cidr)
            }

    private fun isPrivateIp(ip: String): Boolean {
        return PRIVATE_IP_RANGES.any { matcher -> matcher.matches(ip) }
    }

    private fun isFromTrustedProxy(ip: String): Boolean {
        return trustedMatchers.any { matcher -> matcher.matches(ip) }
    }

    fun getClientIp(request: HttpServletRequest): String {
        val remoteAddr = request.remoteAddr

        if (!isFromTrustedProxy(remoteAddr)) {
            if (nginxConfig.requireProxy) {
                logger.warn("Direct connection attempt from $remoteAddr")
                throw SecurityException("No valid client IP in proxy headers")
            }

            return remoteAddr
        }

        // Try X-Forwarded-For first (used by Traefik), then X-Real-IP (used by Nginx)
        val clientIp =
            extractFromXForwardedFor(request, remoteAddr)
                ?: extractFromXRealIp(request, remoteAddr)

        if (clientIp == null) {
            logger.warn("No valid client IP in proxy headers from $remoteAddr")
            if (nginxConfig.requireProxy) {
                throw SecurityException("No valid client IP in proxy headers")
            }
        }

        return rateLimitKey(clientIp ?: remoteAddr)
    }

    private fun extractFromXForwardedFor(
        request: HttpServletRequest,
        proxyIp: String,
    ): String? {
        val header = request.getHeader("X-Forwarded-For") ?: return null

        // Walk the hops right-to-left, skipping our own trusted proxies, and take the first
        // untrusted hop as the real client. Taking the *leftmost* value instead lets a client that
        // sits behind a trusted edge proxy spoof its own IP: everything to the left of the first
        // untrusted hop is attacker-controlled and unverifiable, so it must be ignored. (The edge
        // proxy must be configured to append, not overwrite — its default — for this to hold.)
        return header
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .asReversed()
            .firstNotNullOfOrNull { hop ->
                val normalized = validateAndNormalizeIp(hop, "X-Forwarded-For", proxyIp)
                if (normalized == null || isFromTrustedProxy(normalized)) null else normalized
            }
    }

    private fun extractFromXRealIp(
        request: HttpServletRequest,
        proxyIp: String,
    ): String? {
        return request.getHeader("X-Real-IP")?.let { header ->
            validateAndNormalizeIp(header, "X-Real-IP", proxyIp)
        }
    }

    /**
     * Validates a header-supplied IP and returns its canonical host address, or `null` if it is
     * unusable as a rate-limit key. Private/loopback/link-local and reserved placeholder values are
     * rejected (not just logged) so a spoofed `X-Forwarded-For: 127.0.0.1` can't be trusted, and
     * only IP literals are parsed — never a hostname — so an attacker can't drive a DNS lookup.
     */
    private fun validateAndNormalizeIp(
        ip: String,
        headerName: String,
        proxyIp: String,
    ): String? {
        val trimmedIp = ip.trim()

        if (trimmedIp.isBlank() || INVALID_IPS.contains(trimmedIp.lowercase())) {
            logger.debug("Invalid IP in $headerName: $trimmedIp from proxy $proxyIp")
            return null
        }

        val inetAddr = parseIpLiteral(trimmedIp)
        if (inetAddr == null) {
            logger.warn("Invalid IP format in $headerName: $trimmedIp from proxy $proxyIp")
            return null
        }

        val hostAddress = inetAddr.hostAddress
        if (isPrivateIp(hostAddress)) {
            logger.debug("Rejecting private IP in $headerName: $trimmedIp from proxy $proxyIp")
            return null
        }

        return hostAddress
    }

    /**
     * Parses [value] strictly as an IPv4 or IPv6 literal, returning `null` for anything else. The
     * character-set guards guarantee the string can never be treated as a DNS hostname by
     * [InetAddress.getByName] (colons and all-numeric IPv4 dotted-quads are invalid hostnames), so
     * no network resolution can be triggered from attacker-controlled input.
     */
    private fun parseIpLiteral(value: String): InetAddress? {
        val looksLikeIp =
            value.matches(IPV4_LITERAL) || (value.contains(":") && value.matches(IPV6_LITERAL_CHARS))
        if (!looksLikeIp) return null

        return try {
            InetAddress.getByName(value)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Rate-limit key for a resolved client address. IPv6 clients are bucketed to their /64 so an
     * attacker holding a standard allocation can't rotate through addresses to get a fresh counter
     * per request; IPv4 is used as-is.
     */
    private fun rateLimitKey(hostAddress: String): String {
        val inetAddr = parseIpLiteral(hostAddress) ?: return hostAddress
        if (inetAddr !is Inet6Address) return hostAddress

        val network = inetAddr.address
        for (i in 8 until network.size) network[i] = 0
        return "${InetAddress.getByAddress(network).hostAddress}/64"
    }

    companion object {
        private val PRIVATE_IP_RANGES =
            listOf(
                "10.0.0.0/8",
                "172.16.0.0/12",
                "192.168.0.0/16",
                "127.0.0.0/8",
                "::1/128",
                "fc00::/7",
                "fe80::/10",
            ).map { IpAddressMatcher(it) }

        private val INVALID_IPS =
            listOf(
                "unknown",
                "unavailable",
                "0.0.0.0",
                "::",
            )

        // Dotted-quad only; range validity is left to InetAddress. Both patterns exclude any
        // character a DNS hostname could carry that these don't, keeping literal parsing DNS-free.
        private val IPV4_LITERAL = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
        private val IPV6_LITERAL_CHARS = Regex("""[0-9A-Fa-f:.]+""")
    }
}
