package de.tabmates.server.user.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.user.api.config.IpRateLimit
import de.tabmates.server.user.api.config.TurnstileProtected
import de.tabmates.server.user.api.dto.AuthenticatedUserDto
import de.tabmates.server.user.api.dto.ChangeEmailRequest
import de.tabmates.server.user.api.dto.ChangePasswordRequest
import de.tabmates.server.user.api.dto.ChangeUsernameRequest
import de.tabmates.server.user.api.dto.DeleteAccountRequest
import de.tabmates.server.user.api.dto.EmailRequest
import de.tabmates.server.user.api.dto.LoginRequest
import de.tabmates.server.user.api.dto.MigrateToRegisteredRequest
import de.tabmates.server.user.api.dto.PendingMigrationDto
import de.tabmates.server.user.api.dto.RefreshRequest
import de.tabmates.server.user.api.dto.RegisterAnonymousRequest
import de.tabmates.server.user.api.dto.RegisterRequest
import de.tabmates.server.user.api.dto.ResetPasswordRequest
import de.tabmates.server.user.api.dto.UserDto
import de.tabmates.server.user.api.dto.UserWithPendingEmailDto
import de.tabmates.server.user.api.mappers.toAuthenticatedUserDto
import de.tabmates.server.user.api.mappers.toUserDto
import de.tabmates.server.user.api.mappers.toUserWithPendingEmailDto
import de.tabmates.server.user.infra.ratelimiting.EmailRateLimiter
import de.tabmates.server.user.service.AccountMigrationService
import de.tabmates.server.user.service.AuthService
import de.tabmates.server.user.service.EmailVerificationService
import de.tabmates.server.user.service.PasswordResetService
import de.tabmates.server.user.service.UserProfileService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.TimeUnit

@RestController
@RequestMapping("/api/auth")
class AuthController(
    private val authService: AuthService,
    private val emailVerificationService: EmailVerificationService,
    private val passwordResetService: PasswordResetService,
    private val emailRateLimiter: EmailRateLimiter,
    private val userProfileService: UserProfileService,
    private val accountMigrationService: AccountMigrationService,
) {
    @PostMapping("/register")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    @TurnstileProtected
    fun register(
        @Valid @RequestBody body: RegisterRequest,
    ): UserDto {
        return authService
            .register(
                email = body.email,
                username = body.username,
                password = body.password,
            ).toUserDto()
    }

    @PostMapping("/register-anonymous")
    @IpRateLimit(
        requests = 5,
        duration = 1L,
        unit = TimeUnit.DAYS,
    )
    @TurnstileProtected
    fun registerAnonymous(
        @Valid @RequestBody body: RegisterAnonymousRequest,
    ): AuthenticatedUserDto {
        return authService
            .registerAnonymous(
                username = body.username,
            ).toAuthenticatedUserDto()
    }

    /**
     * Asks for the caller's guest account to become a registered one. This only mails a
     * confirmation link — the migration happens when that link is redeemed through
     * [verifyEmail], so a mistyped address costs a re-submit rather than the account. Re-posting
     * is the resend path.
     */
    @PostMapping("/migrate-to-registered")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun migrateAnonymous(
        @Valid @RequestBody body: MigrateToRegisteredRequest,
    ): PendingMigrationDto {
        return emailRateLimiter.withRateLimit(email = body.email) {
            PendingMigrationDto(
                pendingEmail =
                    accountMigrationService.requestMigration(
                        userId = requestedUserId,
                        email = body.email,
                        password = body.password,
                    ),
            )
        }
    }

    @PostMapping("/login")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    @TurnstileProtected
    fun login(
        @Valid @RequestBody body: LoginRequest,
    ): AuthenticatedUserDto {
        return authService
            .login(
                email = body.email,
                password = body.password,
            ).toAuthenticatedUserDto()
    }

    @PostMapping("/refresh")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun refreshToken(
        @Valid @RequestBody body: RefreshRequest,
    ): AuthenticatedUserDto {
        return authService
            .refresh(refreshToken = body.refreshToken)
            .toAuthenticatedUserDto()
    }

    @PostMapping("/logout")
    fun logout(
        @Valid @RequestBody body: RefreshRequest,
    ) {
        authService.logout(refreshToken = body.refreshToken)
    }

    @PostMapping("/resend-verification")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun resendVerification(
        @Valid @RequestBody body: EmailRequest,
    ) {
        emailRateLimiter.withRateLimit(
            email = body.email,
        ) {
            emailVerificationService.resendVerificationEmail(email = body.email)
        }
    }

    @GetMapping("/verify")
    fun verifyEmail(
        @RequestParam token: String,
    ) {
        emailVerificationService.verifyEmail(token)
    }

    @PostMapping("/forgot-password")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    @TurnstileProtected
    fun forgotPassword(
        @Valid @RequestBody body: EmailRequest,
    ) {
        emailRateLimiter.withRateLimit(email = body.email) {
            passwordResetService.requestPasswordReset(
                email = body.email,
            )
        }
    }

    @PostMapping("/reset-password")
    fun resetPassword(
        @Valid @RequestBody body: ResetPasswordRequest,
    ) {
        passwordResetService.resetPassword(
            token = body.token,
            newPassword = body.newPassword,
        )
    }

    @PostMapping("/change-password")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun changePassword(
        @Valid @RequestBody body: ChangePasswordRequest,
    ) {
        passwordResetService.changePassword(
            userId = requestedUserId,
            oldPassword = body.oldPassword,
            newPassword = body.newPassword,
        )
    }

    @PostMapping("/change-username")
    @IpRateLimit(
        requests = 10,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun changeUsername(
        @Valid @RequestBody body: ChangeUsernameRequest,
    ): UserDto {
        return userProfileService
            .changeUsername(
                userId = requestedUserId,
                newUsername = body.newUsername,
            ).toUserDto()
    }

    @PostMapping("/change-email")
    @IpRateLimit(
        requests = 3,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun changeEmail(
        @Valid @RequestBody body: ChangeEmailRequest,
    ) {
        emailRateLimiter.withRateLimit(email = body.newEmail) {
            userProfileService.changeEmail(
                userId = requestedUserId,
                newEmail = body.newEmail,
                password = body.password,
            )
        }
    }

    /**
     * The caller's own account. Clients read this on resume to pick up a change confirmed on
     * another device — most importantly a guest-to-registered migration, which flips `userType`
     * without the session noticing.
     */
    @GetMapping("/account")
    fun getAccount(): UserWithPendingEmailDto {
        return userProfileService.getUserWithPendingEmail(userId = requestedUserId).toUserWithPendingEmailDto()
    }

    @DeleteMapping("/account")
    @IpRateLimit(
        requests = 5,
        duration = 1L,
        unit = TimeUnit.HOURS,
    )
    fun deleteAccount(
        @RequestBody(required = false) body: DeleteAccountRequest?,
    ) {
        userProfileService.deleteAccount(
            userId = requestedUserId,
            password = body?.password,
        )
    }
}
