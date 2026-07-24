package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.infra.security.TokenGenerator
import de.tabmates.server.user.domain.exception.InvalidCredentialsException
import de.tabmates.server.user.domain.exception.SamePasswordException
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.infra.database.entities.PasswordResetTokenEntity
import de.tabmates.server.user.infra.database.repositories.PasswordResetTokenRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.ratelimiting.IpRateLimiter
import de.tabmates.server.user.infra.security.PasswordEncoder
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.repository.findByIdOrNull
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class PasswordResetService(
    private val registeredUserRepository: RegisteredUserRepository,
    private val passwordResetTokenRepository: PasswordResetTokenRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val passwordEncoder: PasswordEncoder,
    private val eventPublisher: EventPublisher,
    private val ipRateLimiter: IpRateLimiter,
    @param:Value("\${tabmates.email.reset-password.expiry-minutes}") private val expiryMinutes: Long,
) {
    @Transactional
    fun requestPasswordReset(email: String) {
        val user = registeredUserRepository.findByEmail(email.trim()) ?: return

        passwordResetTokenRepository.invalidateActiveTokensForUser(user)

        val plaintextToken = TokenGenerator.generateSecureToken()
        val hashedToken = TokenGenerator.hashToken(plaintextToken)

        val token =
            PasswordResetTokenEntity(
                user = user,
                hashedToken = hashedToken,
                expiresAt = Instant.now().plus(expiryMinutes, ChronoUnit.MINUTES),
            )
        passwordResetTokenRepository.save(token)

        eventPublisher.publish(
            event =
                UserEvent.RequestResetPassword(
                    userId = user.id!!,
                    email = user.email,
                    username = user.username,
                    passwordResetToken = plaintextToken,
                    expiresInMinutes = expiryMinutes,
                ),
        )
    }

    @Transactional
    fun resetPassword(
        token: String,
        newPassword: String,
    ) {
        val hashedToken = TokenGenerator.hashToken(token)
        val resetToken =
            passwordResetTokenRepository.findByHashedToken(hashedToken)
                ?: throw InvalidTokenException("Invalid password reset token")

        if (resetToken.isUsed) {
            throw InvalidTokenException("Password reset token has already been used")
        }

        if (resetToken.isExpired) {
            throw InvalidTokenException("Password reset token has expired")
        }

        val user = resetToken.user

        if (passwordEncoder.matches(newPassword, user.hashedPassword)) {
            throw SamePasswordException()
        }

        val hashedNewPassword = passwordEncoder.encode(newPassword)
        registeredUserRepository.save(
            user.apply {
                this.hashedPassword = hashedNewPassword
            },
        )
        passwordResetTokenRepository.save(
            resetToken.apply {
                usedAt = Instant.now()
            },
        )

        refreshTokenRepository.deleteByUserId(user.id!!)
    }

    @Transactional
    fun changePassword(
        userId: UserId,
        oldPassword: String,
        newPassword: String,
    ) {
        val user = registeredUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()

        // Per-account cap on old-password guesses: the per-IP limit alone doesn't stop a stolen
        // access token being used to brute-force the current password from rotating IPs.
        ipRateLimiter.withRateLimit(
            ipAddress = "change-password:$userId",
            maxRequestsPerIp = MAX_CHANGE_PASSWORD_ATTEMPTS,
            resetsIn = CHANGE_PASSWORD_WINDOW,
        ) {
            if (!passwordEncoder.matches(oldPassword, user.hashedPassword)) {
                throw InvalidCredentialsException()
            }
        }

        if (oldPassword == newPassword) {
            throw SamePasswordException()
        }

        refreshTokenRepository.deleteByUserId(user.id!!)

        val newHashedPassword = passwordEncoder.encode(newPassword)
        registeredUserRepository.save(
            user.apply {
                this.hashedPassword = newHashedPassword
            },
        )
    }

    @Scheduled(cron = "0 0 3 * * *") // Every day at 3 AM
    @Transactional
    fun cleanupExpiredTokens() {
        passwordResetTokenRepository.deleteByExpiresAtLessThan(Instant.now())
    }

    companion object {
        private const val MAX_CHANGE_PASSWORD_ATTEMPTS = 5
        private val CHANGE_PASSWORD_WINDOW = Duration.ofHours(1)
    }
}
