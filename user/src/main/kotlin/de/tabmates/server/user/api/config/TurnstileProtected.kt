package de.tabmates.server.user.api.config

/**
 * Marks a handler that requires a Cloudflare Turnstile challenge for browser (web) traffic.
 * Enforced by [TurnstileInterceptor]; native clients (no web Origin) are exempt.
 */
annotation class TurnstileProtected
