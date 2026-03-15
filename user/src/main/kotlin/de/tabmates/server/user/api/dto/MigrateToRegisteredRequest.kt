package de.tabmates.server.user.api.dto

import de.tabmates.server.user.api.util.Password
import de.tabmates.server.user.api.util.ValidEmail

data class MigrateToRegisteredRequest(
    @field:ValidEmail
    val email: String,
    @field:Password
    val password: String,
)
