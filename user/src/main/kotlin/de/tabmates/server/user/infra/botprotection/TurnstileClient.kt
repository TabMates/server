package de.tabmates.server.user.infra.botprotection

/**
 * Port over the Cloudflare Turnstile siteverify call. Kept separate from [TurnstileVerifier] so the
 * gating logic (enabled flag, web-vs-native, missing token) can be unit-tested without HTTP.
 */
interface TurnstileClient {
    /** Returns true when Cloudflare confirms the token belongs to a genuine (human) challenge. */
    fun isHuman(token: String): Boolean
}
