package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.domain.exception.EmailNotVerifiedException
import de.tabmates.server.user.domain.exception.InvalidCredentialsException
import de.tabmates.server.user.domain.exception.SameEmailException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.domain.model.User
import de.tabmates.server.user.domain.model.UserWithPendingEmail
import de.tabmates.server.user.infra.database.entities.EmailVerificationTokenPurpose
import de.tabmates.server.user.infra.database.entities.PendingUserDeletionEntity
import de.tabmates.server.user.infra.database.mappers.toUser
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.EmailVerificationTokenRepository
import de.tabmates.server.user.infra.database.repositories.PasswordResetTokenRepository
import de.tabmates.server.user.infra.database.repositories.PendingUserDeletionRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import de.tabmates.server.user.service.deletion.UserDeletionCommittedEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserProfileService(
    private val registeredUserRepository: RegisteredUserRepository,
    private val anonymousUserRepository: AnonymousUserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val emailVerificationTokenRepository: EmailVerificationTokenRepository,
    private val passwordResetTokenRepository: PasswordResetTokenRepository,
    private val pendingUserDeletionRepository: PendingUserDeletionRepository,
    private val emailVerificationService: EmailVerificationService,
    private val accountMigrationService: AccountMigrationService,
    private val passwordEncoder: PasswordEncoder,
    private val eventPublisher: EventPublisher,
    private val applicationEventPublisher: ApplicationEventPublisher,
) {
    /**
     * The caller's own account, including any address still awaiting confirmation — the migration
     * target for a guest, the change-email target for a registered user. Clients poll this to pick
     * up a confirmation that was clicked on another device.
     */
    @Transactional(readOnly = true)
    fun getUserWithPendingEmail(userId: UserId): UserWithPendingEmail {
        registeredUserRepository.findByIdOrNull(userId)?.let { registeredUser ->
            return UserWithPendingEmail(
                user = registeredUser.toUser(),
                pendingEmail = registeredUser.pendingEmail,
            )
        }

        val anonymousUser = anonymousUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()
        return UserWithPendingEmail(
            user = anonymousUser.toUser(),
            pendingEmail = accountMigrationService.pendingEmailFor(userId),
        )
    }

    @Transactional
    fun changeUsername(
        userId: UserId,
        newUsername: String,
    ): User {
        val trimmedUsername = newUsername.trim()

        registeredUserRepository.findByIdOrNull(userId)?.let { registeredUser ->
            val oldUsername = registeredUser.username
            registeredUser.username = trimmedUsername
            val savedUser = registeredUserRepository.save(registeredUser).toUser()
            eventPublisher.publish(
                event =
                    UserEvent.UsernameUpdated(
                        userId = userId,
                        oldUsername = oldUsername,
                        newUsername = trimmedUsername,
                    ),
            )
            return savedUser
        }

        val anonymousUser = anonymousUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()
        val oldUsername = anonymousUser.username
        anonymousUser.username = trimmedUsername
        val savedUser = anonymousUserRepository.save(anonymousUser).toUser()
        eventPublisher.publish(
            event =
                UserEvent.UsernameUpdated(
                    userId = userId,
                    oldUsername = oldUsername,
                    newUsername = trimmedUsername,
                ),
        )
        return savedUser
    }

    @Transactional
    fun changeEmail(
        userId: UserId,
        newEmail: String,
        password: String,
    ) {
        // Registered users only — anonymous accounts have no email or password
        val user = registeredUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()

        if (!passwordEncoder.matches(password, user.hashedPassword)) {
            throw InvalidCredentialsException()
        }

        if (!user.hasVerifiedEmail) {
            throw EmailNotVerifiedException()
        }

        val trimmedEmail = newEmail.trim()

        if (trimmedEmail == user.email) {
            throw SameEmailException()
        }

        if (registeredUserRepository.findByEmail(trimmedEmail) != null) {
            throw UserAlreadyExistsException()
        }

        user.pendingEmail = trimmedEmail
        registeredUserRepository.save(user)

        val token =
            emailVerificationService.createVerificationToken(
                userEntity = user,
                purpose = EmailVerificationTokenPurpose.EMAIL_CHANGE,
                pendingEmail = trimmedEmail,
            )

        eventPublisher.publish(
            event =
                UserEvent.RequestEmailChange(
                    userId = userId,
                    newEmail = trimmedEmail,
                    username = user.username,
                    verificationToken = token.token,
                ),
        )
    }

    /**
     * Deletes the caller's own account. Registered users must confirm with their password;
     * anonymous users have none, so a valid session is sufficient. Own-schema data (refresh,
     * verification and reset tokens, then the user row) is removed synchronously in FK order.
     *
     * Cross-module cleanup (device tokens, group participation) happens asynchronously via
     * [UserEvent.Deleted]. That publish is deferred to AFTER_COMMIT (so it never fires for a delete
     * that rolls back) and backed by a [PendingUserDeletionEntity] marker written in this same
     * transaction, so a broker outage can't silently orphan the cross-module PII — the deletion
     * sweep re-publishes any unconfirmed marker.
     */
    @Transactional
    fun deleteAccount(
        userId: UserId,
        password: String?,
    ) {
        val registeredUser = registeredUserRepository.findByIdOrNull(userId)
        val username: String

        if (registeredUser != null) {
            if (password == null || !passwordEncoder.matches(password, registeredUser.hashedPassword)) {
                throw InvalidCredentialsException()
            }
            username = registeredUser.username

            refreshTokenRepository.deleteByUserId(userId)
            emailVerificationTokenRepository.deleteByUser(registeredUser)
            passwordResetTokenRepository.deleteByUser(registeredUser)
            registeredUserRepository.delete(registeredUser)
        } else {
            val anonymousUser = anonymousUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()
            username = anonymousUser.username

            refreshTokenRepository.deleteByUserId(userId)
            // An outstanding migration link would otherwise re-create this account as a registered
            // user long after it was deleted.
            accountMigrationService.deletePendingMigration(userId)
            anonymousUserRepository.delete(anonymousUser)
        }

        pendingUserDeletionRepository.save(PendingUserDeletionEntity(userId = userId, username = username))
        applicationEventPublisher.publishEvent(UserDeletionCommittedEvent(userId = userId, username = username))
    }
}
