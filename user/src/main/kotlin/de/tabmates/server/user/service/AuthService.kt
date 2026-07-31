package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.exception.InvalidTokenException
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.common.service.JwtService
import de.tabmates.server.user.domain.exception.EmailNotVerifiedException
import de.tabmates.server.user.domain.exception.InvalidCredentialsException
import de.tabmates.server.user.domain.exception.UserAlreadyExistsException
import de.tabmates.server.user.domain.exception.UserNotAnonymousException
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.domain.model.AuthenticatedUser
import de.tabmates.server.user.domain.model.User
import de.tabmates.server.user.domain.model.UserType
import de.tabmates.server.user.infra.database.entities.AnonymousUserEntity
import de.tabmates.server.user.infra.database.entities.RefreshTokenEntity
import de.tabmates.server.user.infra.database.entities.RegisteredUserEntity
import de.tabmates.server.user.infra.database.mappers.toUser
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RefreshTokenRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.infra.security.PasswordEncoder
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

@Service
class AuthService(
    private val registeredUserRepository: RegisteredUserRepository,
    private val anonymousUserRepository: AnonymousUserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val jwtService: JwtService,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val emailVerificationService: EmailVerificationService,
    private val eventPublisher: EventPublisher,
) {
    private val registeredUserRefreshTokenValidity = 60.days
    private val anonymousUserRefreshTokenValidity = 365.days
    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun register(
        email: String,
        username: String,
        password: String,
    ): User {
        val trimmedEmail = email.trim()
        val user = registeredUserRepository.findByEmail(email = trimmedEmail)
        if (user != null) {
            throw UserAlreadyExistsException()
        }

        val savedUser =
            registeredUserRepository
                .saveAndFlush(
                    RegisteredUserEntity(
                        email = trimmedEmail,
                        username = username.trim(),
                        hashedPassword = passwordEncoder.encode(password),
                    ),
                ).toUser()

        val emailToken = emailVerificationService.createVerificationToken(trimmedEmail)

        eventPublisher.publish(
            event =
                UserEvent.Created(
                    userId = savedUser.id,
                    email = savedUser.email!!,
                    username = savedUser.username,
                    verificationToken = emailToken.token,
                ),
        )

        return savedUser
    }

    @Transactional
    fun registerAnonymous(username: String): AuthenticatedUser {
        val savedUser =
            anonymousUserRepository
                .saveAndFlush(
                    AnonymousUserEntity(
                        username = username.trim(),
                    ),
                ).toUser()

        val accessToken = jwtService.generateAccessToken(savedUser.id)
        val refreshToken = jwtService.generateRefreshToken(savedUser.id, anonymousUserRefreshTokenValidity)

        storeRefreshToken(savedUser.id, refreshToken, anonymousUserRefreshTokenValidity)

        eventPublisher.publish(
            event =
                UserEvent.AnonymousUserCreated(
                    userId = savedUser.id,
                    username = savedUser.username,
                ),
        )

        return AuthenticatedUser(
            user = savedUser,
            accessToken = accessToken,
            refreshToken = refreshToken,
        )
    }

    @Transactional
    fun login(
        email: String,
        password: String,
    ): AuthenticatedUser {
        val user =
            registeredUserRepository.findByEmail(email.trim())
                ?: throw InvalidCredentialsException()

        val passwordMatches =
            passwordEncoder.matches(
                rawPassword = password,
                hashedPassword = user.hashedPassword,
            )
        if (!passwordMatches) {
            throw InvalidCredentialsException()
        }

        if (!user.hasVerifiedEmail) {
            throw EmailNotVerifiedException()
        }

        return user.id?.let { userId ->
            val accessToken = jwtService.generateAccessToken(userId)
            val refreshToken = jwtService.generateRefreshToken(userId, registeredUserRefreshTokenValidity)

            storeRefreshToken(userId, refreshToken, registeredUserRefreshTokenValidity)
            registeredUserRepository.touchLastSignedInAt(userId, Instant.now())

            AuthenticatedUser(
                user = user.toUser(),
                accessToken = accessToken,
                refreshToken = refreshToken,
            )
        } ?: throw UserNotFoundException()
    }

    @Transactional
    fun refresh(refreshToken: String): AuthenticatedUser {
        if (!jwtService.validateRefreshToken(refreshToken)) {
            throw InvalidTokenException(message = "Invalid refresh token")
        }

        val userId = jwtService.getUserIdFromToken(refreshToken)
        val user =
            registeredUserRepository.findByIdOrNull(userId)?.toUser()
                ?: anonymousUserRepository.findByIdOrNull(userId)?.toUser()
                ?: throw UserNotFoundException()
        val hashed = hashToken(refreshToken)

        refreshTokenRepository.findByUserIdAndHashedToken(
            userId = userId,
            hashedToken = hashed,
        ) ?: run {
            // The JWT is well-formed and unexpired (validated above) but its hash isn't stored:
            // rotation deletes a token's row the moment it's used, so this is a replay of an
            // already-rotated token — i.e. a stolen token being reused. Revoke every session for
            // the user so both the thief and the victim are forced to re-authenticate.
            logger.warn("Refresh token reuse detected for user {}; revoking all sessions", userId)
            refreshTokenRepository.deleteByUserId(userId)
            throw InvalidTokenException(message = "Invalid refresh token")
        }

        refreshTokenRepository.deleteByUserIdAndHashedToken(
            userId = userId,
            hashedToken = hashed,
        )

        val refreshTokenValidity = getRefreshTokenValidity(user.userType)
        val newAccessToken = jwtService.generateAccessToken(userId)
        val newRefreshToken = jwtService.generateRefreshToken(userId, refreshTokenValidity)

        storeRefreshToken(userId, newRefreshToken, refreshTokenValidity)
        when (user.userType) {
            UserType.REGISTERED -> registeredUserRepository.touchLastSignedInAt(userId, Instant.now())
            UserType.ANONYMOUS -> anonymousUserRepository.touchLastSignedInAt(userId, Instant.now())
        }

        return AuthenticatedUser(
            user = user,
            accessToken = newAccessToken,
            refreshToken = newRefreshToken,
        )
    }

    @Transactional
    fun migrateAnonymousToRegistered(
        userId: UserId,
        email: String,
        password: String,
    ): User {
        val anonymousUser =
            anonymousUserRepository.findByIdOrNull(userId)
                ?: throw UserNotAnonymousException()

        val trimmedEmail = email.trim()

        val existingUser =
            registeredUserRepository.findByEmail(email = trimmedEmail)
                ?: registeredUserRepository.findByIdOrNull(userId)
        if (existingUser != null) {
            throw UserAlreadyExistsException()
        }

        anonymousUserRepository.deleteById(userId)

        // saveAndFlush() doesn't work here and throws a StaleObjectStateException
        // as the entities id isn't null. That's why we need to insert the entity
        // directly and then fetch it again.
        registeredUserRepository.insertWithId(
            id = userId,
            email = trimmedEmail,
            username = anonymousUser.username,
            hashedPassword = passwordEncoder.encode(password),
        )
        val savedUser =
            registeredUserRepository.findByEmail(trimmedEmail)?.toUser()
                ?: throw UserNotFoundException()

        refreshTokenRepository.deleteByUserId(userId)

        val emailToken = emailVerificationService.createVerificationToken(trimmedEmail)

        eventPublisher.publish(
            event =
                UserEvent.AnonymousToRegisteredMigrated(
                    userId = savedUser.id,
                    email = savedUser.email!!,
                    username = savedUser.username,
                    verificationToken = emailToken.token,
                ),
        )

        return savedUser
    }

    @Transactional
    fun logout(refreshToken: String) {
        val userId = jwtService.getUserIdFromToken(refreshToken)
        val hashed = hashToken(refreshToken)

        refreshTokenRepository.deleteByUserIdAndHashedToken(
            userId = userId,
            hashedToken = hashed,
        )
    }

    private fun storeRefreshToken(
        userId: UserId,
        token: String,
        validity: Duration,
    ) {
        val hashedToken = hashToken(token)
        val expiresAt = Instant.now().plusMillis(validity.inWholeMilliseconds)

        refreshTokenRepository.save(
            RefreshTokenEntity(
                userId = userId,
                expiresAt = expiresAt,
                hashedToken = hashedToken,
            ),
        )
    }

    private fun hashToken(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(token.encodeToByteArray())
        return Base64.getEncoder().encodeToString(hashBytes)
    }

    private fun getRefreshTokenValidity(userType: UserType): Duration {
        return when (userType) {
            UserType.REGISTERED -> registeredUserRefreshTokenValidity
            UserType.ANONYMOUS -> anonymousUserRefreshTokenValidity
        }
    }

    @Scheduled(cron = "0 0 3 * * *") // Every day at 3 AM
    @Transactional
    fun cleanupExpiredRefreshTokens() {
        refreshTokenRepository.deleteByExpiresAtLessThan(Instant.now())
    }
}
