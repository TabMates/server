package de.tabmates.server.user.domain.model

data class EmailVerificationToken(
    val id: Long,
    val token: String,
    val hashedToken: String,
    val user: User,
)
