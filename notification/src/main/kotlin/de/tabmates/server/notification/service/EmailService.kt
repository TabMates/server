package de.tabmates.server.notification.service

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.notification.infra.config.EmailQuotaConfig
import de.tabmates.server.notification.infra.redis.EmailQuotaLimiter
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.mail.MailException
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Service
import org.springframework.web.util.UriComponentsBuilder
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@Service
class EmailService(
    private val javaMailSender: JavaMailSender,
    private val templateService: EmailTemplateService,
    private val emailQuotaLimiter: EmailQuotaLimiter,
    private val emailQuotaConfig: EmailQuotaConfig,
    @param:Value("\${tabmates.email.from}")
    private val emailFrom: String,
    @param:Value("\${tabmates.public-base-url}")
    private val baseUrl: String,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun sendVerificationEmail(
        email: String,
        username: String,
        userId: UserId,
        token: String,
    ) {
        logger.info("Sending verification email to user $userId")

        val verificationUrl = clientUrl("verify", token)

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/account-verification",
                variables =
                    mapOf(
                        "username" to username,
                        "verificationUrl" to verificationUrl,
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Verify your account",
            htmlContent = htmlContent,
        )
    }

    fun sendPasswordResetEmail(
        email: String,
        username: String,
        userId: UserId,
        token: String,
        expiresIn: Duration,
    ) {
        logger.info("Sending password reset email for user $userId")

        val resetPasswordUrl = clientUrl("reset-password", token)

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/reset-password",
                variables =
                    mapOf(
                        "username" to username,
                        "resetPasswordUrl" to resetPasswordUrl,
                        "expiresInMinutes" to expiresIn.toMinutes(),
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Reset your password",
            htmlContent = htmlContent,
        )
    }

    /**
     * Confirms the address a guest wants to register with. Deliberately not
     * [sendVerificationEmail]: no account exists at this address yet, and the migration only
     * happens once this link is clicked.
     */
    fun sendMigrationVerificationEmail(
        email: String,
        username: String,
        userId: UserId,
        token: String,
    ) {
        logger.info("Sending migration verification email to user $userId")

        val verificationUrl = clientUrl("verify", token)

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/migration-verification",
                variables =
                    mapOf(
                        "username" to username,
                        "verificationUrl" to verificationUrl,
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Confirm your email to keep your TabMates account",
            htmlContent = htmlContent,
        )
    }

    fun sendEmailChangeVerification(
        email: String,
        username: String,
        userId: UserId,
        token: String,
    ) {
        logger.info("Sending email change verification to user $userId")

        val verificationUrl = clientUrl("verify", token)

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/change-email-verification",
                variables =
                    mapOf(
                        "username" to username,
                        "verificationUrl" to verificationUrl,
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Confirm your new email address",
            htmlContent = htmlContent,
        )
    }

    fun sendEmailChangedNotice(
        email: String,
        username: String,
        userId: UserId,
        newEmail: String,
    ) {
        logger.info("Sending email changed notice to user $userId")

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/email-changed-notice",
                variables =
                    mapOf(
                        "username" to username,
                        "newEmail" to newEmail,
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Your TabMates email address was changed",
            htmlContent = htmlContent,
        )
    }

    /**
     * Final notice before the retention sweep deletes a dormant account. Carries no token: there is
     * nothing to confirm, and signing in is what cancels the deletion, so the call to action is
     * simply the app itself.
     */
    fun sendInactivityWarningEmail(
        email: String,
        username: String,
        userId: UserId,
        lastSignedInAt: Instant,
        scheduledDeletionAt: Instant,
    ) {
        logger.info("Sending inactivity deletion warning to user $userId")

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/inactivity-warning",
                variables =
                    mapOf(
                        "username" to username,
                        "lastSignInDate" to DELETION_DATE_FORMAT.format(lastSignedInAt),
                        "scheduledDeletionDate" to DELETION_DATE_FORMAT.format(scheduledDeletionAt),
                        "signInUrl" to baseUrl.trimEnd('/'),
                    ),
            )

        sendHtmlEmail(
            to = email,
            subject = "Your TabMates account will be deleted soon",
            htmlContent = htmlContent,
        )
    }

    /** Builds `{public}/{route}/{token}` – the token is a path segment, not a query parameter. */
    private fun clientUrl(
        route: String,
        token: String,
    ): String =
        UriComponentsBuilder
            .fromUriString(baseUrl.trimEnd('/'))
            .pathSegment(route, token)
            .encode()
            .build()
            .toUriString()

    private fun sendHtmlEmail(
        to: String,
        subject: String,
        htmlContent: String,
    ) {
        val result = emailQuotaLimiter.checkAndRecord()
        maybeSendQuotaAlert(result.count)
        if (!result.allowed) {
            logger.warn("Email quota threshold reached – skipping email (subject: \"$subject\")")
            return
        }
        doSend(to, subject, htmlContent)
    }

    /**
     * Dedicated path for quota-alert emails.
     * Counts against the quota but never triggers further milestone checks,
     * preventing any possibility of recursive alerting.
     */
    private fun sendAlertEmail(
        to: String,
        subject: String,
        htmlContent: String,
    ) {
        val result = emailQuotaLimiter.checkAndRecord()
        if (!result.allowed) {
            logger.warn("Email quota threshold reached – still sending quota alert email")
        }
        doSend(to, subject, htmlContent)
    }

    private fun doSend(
        to: String,
        subject: String,
        htmlContent: String,
    ) {
        val message = javaMailSender.createMimeMessage()
        MimeMessageHelper(message, true, "UTF-8").apply {
            setFrom(emailFrom)
            setTo(to)
            setSubject(subject)
            setText(htmlContent, true)
            // Inline brand logo referenced as <img src="cid:tabmatesLogo"> in the templates.
            // Must be added after setText (JavaMail multipart ordering requirement).
            addInline("tabmatesLogo", ClassPathResource("templates/emails/images/tabmates-logo.png"), "image/png")
        }
        try {
            javaMailSender.send(message)
        } catch (e: MailException) {
            logger.error("Failed to send email", e)
        }
    }

    /**
     * Checks whether [count] has just crossed a configured alert milestone and,
     * if an alert address is configured, sends the notification email.
     */
    private fun maybeSendQuotaAlert(count: Long) {
        val alertEmail = emailQuotaConfig.alertEmail
        if (alertEmail.isBlank()) return
        if (count.toInt() !in emailQuotaConfig.alertMilestones) return

        logger.info("Email quota milestone reached: $count/${emailQuotaConfig.threshold} – sending alert email")

        val htmlContent =
            templateService.processTemplate(
                templateName = "emails/quota-alert",
                variables =
                    mapOf(
                        "sentCount" to count,
                        "threshold" to emailQuotaConfig.threshold,
                        "limit" to emailQuotaConfig.limit,
                        "windowHours" to emailQuotaConfig.windowHours,
                    ),
            )

        sendAlertEmail(
            to = alertEmail,
            subject = "TabMates email quota alert – $count/${emailQuotaConfig.threshold} emails sent",
            htmlContent = htmlContent,
        )
    }

    companion object {
        /** UTC, because the deletion cutoff is evaluated in UTC and we cannot know the reader's zone. */
        private val DELETION_DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter
                .ofPattern("d MMMM yyyy", Locale.ENGLISH)
                .withZone(ZoneOffset.UTC)
    }
}
