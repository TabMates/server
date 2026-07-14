package de.tabmates.server.user.api.dto

// Password is required for registered accounts (verified server-side) but absent for
// anonymous accounts, which have no password — hence nullable.
data class DeleteAccountRequest(
    val password: String? = null,
)
