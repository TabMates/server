package de.tabmates.server.user.api.dto

/**
 * Response of `GET /api/app-version`.
 *
 * The field names are **the client's**, not this codebase's: `features/appupdate` in `TabMates/app`
 * already declares this shape (`AppVersionDto`, `@Serializable`) and released builds already call
 * the route, so renaming anything here breaks clients that can no longer be updated. Serialized
 * verbatim — no global Jackson naming strategy is configured.
 */
data class AppVersionDto(
    val latestVersion: String,
    val minSupportedVersion: String,
    val updateUrl: String,
)
