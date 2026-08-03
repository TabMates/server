package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.infra.security.TokenGenerator
import de.tabmates.server.user.domain.exception.EmailVerificationTokenAlreadyUsedException
import de.tabmates.server.user.domain.exception.EmailVerificationTokenExpiredException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.domain.exception.UserNotAnonymousException
import de.tabmates.server.user.infra.database.entities.PendingMigrationEntity
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.PendingMigrationRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.repository.findByIdOrNull
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Turns a guest account into a registered one, in two steps: request, then redeem.
 *
 * The order matters. Migrating on request would set `has_verified_email = false` on an account
 * whose only credential *was* the session — and since [AuthService.login] refuses unverified
 * accounts, a mistyped address would strand the account and every group in it with no way back.
 * So [requestMigration] changes nothing at all, and [confirmMigration] does the whole migration
 * once the address is proven. A typo costs one re-submit, and the guest keeps using the app
 * throughout.
 *
 * This deliberately does not depend on `RefreshTokenRepository`: the redemption must leave the
 * user's sessions alone. The id and the credentials holder are unchanged, the requester *is* the
 * session holder, and revoking would sign out the very device that asked.
 */
@Service
class AccountMigrationService(
    private val anonymousUserRepository: AnonymousUserRepository,
    private val registeredUserRepository: RegisteredUserRepository,
    private val pendingMigrationRepository: PendingMigrationRepository,
    private val passwordEncoder: PasswordEncoder,
    private val eventPublisher: EventPublisher,
    @param:Value("\${tabmates.email.verification.expiry-hours}") private val expiryHours: Long,
) {
    /**
     * Records the request and mails a confirmation link. Nothing on the account is touched —
     * `users_anonymous`, `users_registered` and `refresh_tokens` are all left as they were.
     *
     * Re-requesting is also the resend path: the caller has at most one pending migration, so a
     * second request overwrites the first and the previously mailed link stops working.
     *
     * @return the address the link was sent to.
     */
    @Transactional
    fun requestMigration(
        userId: UserId,
        email: String,
        password: String,
    ): String {
        val anonymousUser =
            anonymousUserRepository.findByIdOrNull(userId)
                ?: throw UserNotAnonymousException()

        val trimmedEmail = email.trim()

        if (registeredUserRepository.findByEmail(trimmedEmail) != null) {
            throw UserAlreadyExistsException()
        }

        val plaintextToken = TokenGenerator.generateSecureToken()
        val hashedToken = TokenGenerator.hashToken(plaintextToken)
        val hashedPassword = passwordEncoder.encode(password)
        val expiresAt = Instant.now().plus(expiryHours, ChronoUnit.HOURS)

        val pendingMigration =
            pendingMigrationRepository.findByIdOrNull(userId)?.apply {
                this.email = trimmedEmail
                this.hashedPassword = hashedPassword
                this.hashedToken = hashedToken
                this.expiresAt = expiresAt
                this.usedAt = null
            } ?: PendingMigrationEntity(
                userId = userId,
                email = trimmedEmail,
                hashedPassword = hashedPassword,
                hashedToken = hashedToken,
                expiresAt = expiresAt,
            )

        // The id is assigned rather than generated, so Spring Data sees a non-null id, treats the
        // entity as not-new and routes this through merge() — an extra SELECT before the INSERT on
        // the create path. That is the same shape PendingUserDeletionEntity already uses, and the
        // return value is deliberately unused: nothing below reads the entity back.
        pendingMigrationRepository.save(pendingMigration)

        eventPublisher.publish(
            event =
                UserEvent.RequestAnonymousMigration(
                    userId = userId,
                    email = trimmedEmail,
                    username = anonymousUser.username,
                    verificationToken = plaintextToken,
                ),
        )

        return trimmedEmail
    }

    /**
     * Redeems a link from [requestMigration] and performs the migration. Reached through
     * `GET /api/auth/verify`, which falls through to here for a token that is not an
     * `email_verification_tokens` row.
     */
    @Transactional
    fun confirmMigration(token: String) {
        val pendingMigration =
            pendingMigrationRepository.findByHashedToken(TokenGenerator.hashToken(token))
                ?: throw InvalidTokenException("Email verification token is invalid")

        if (pendingMigration.isUsed) {
            throw EmailVerificationTokenAlreadyUsedException()
        }

        if (pendingMigration.isExpired) {
            throw EmailVerificationTokenExpiredException()
        }

        // The guest may have deleted their account since requesting. Their pending row is dropped
        // in the same transaction as that delete, so this is belt and braces — without it, a link
        // that outlived its account would resurrect it as a registered user.
        val anonymousUser =
            anonymousUserRepository.findByIdOrNull(pendingMigration.userId)
                ?: throw InvalidTokenException("Email verification token is invalid")

        // Another account may have claimed the address since the migration was requested
        if (registeredUserRepository.findByEmail(pendingMigration.email) != null) {
            throw UserAlreadyExistsException()
        }

        pendingMigration.usedAt = Instant.now()
        pendingMigrationRepository.save(pendingMigration)

        anonymousUserRepository.deleteById(pendingMigration.userId)

        // saveAndFlush() doesn't work here and throws a StaleObjectStateException
        // as the entities id isn't null. That's why we need to insert the entity directly.
        registeredUserRepository.insertWithId(
            id = pendingMigration.userId,
            email = pendingMigration.email,
            username = anonymousUser.username,
            hashedPassword = pendingMigration.hashedPassword,
        )

        eventPublisher.publish(
            event =
                UserEvent.AnonymousToRegisteredMigrated(
                    userId = pendingMigration.userId,
                    email = pendingMigration.email,
                    username = anonymousUser.username,
                ),
        )
    }

    /** The address a guest is currently being asked to confirm, or null if there is no live request. */
    @Transactional(readOnly = true)
    fun pendingEmailFor(userId: UserId): String? {
        return pendingMigrationRepository
            .findByIdOrNull(userId)
            ?.takeIf { !it.isUsed && !it.isExpired }
            ?.email
    }

    /**
     * Drops a guest's outstanding request. Called when the account is deleted, so a link that is
     * still in someone's inbox cannot re-create the account it was mailed for.
     */
    @Transactional
    fun deletePendingMigration(userId: UserId) {
        pendingMigrationRepository.deleteById(userId)
    }

    @Transactional
    @Scheduled(cron = "0 0 3 * * *") // Every day at 3 AM
    fun cleanupExpiredPendingMigrations() {
        pendingMigrationRepository.deleteByExpiresAtLessThan(Instant.now())
    }
}
