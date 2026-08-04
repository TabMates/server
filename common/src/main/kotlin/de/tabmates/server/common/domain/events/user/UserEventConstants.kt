package de.tabmates.server.common.domain.events.user

object UserEventConstants {
    const val USER_EXCHANGE = "user.events"

    const val USER_CREATED_KEY = "user.created"
    const val USER_VERIFIED = "user.verified"
    const val USER_REQUEST_RESEND_VERIFICATION = "user.request_resend_verification"
    const val USER_REQUEST_RESET_PASSWORD = "user.request_reset_password"
    const val USER_ANONYMOUS_CREATED = "user.anonymous_created"
    const val USER_USERNAME_UPDATED = "user.username_updated"
    const val USER_REQUEST_ANONYMOUS_MIGRATION = "user.request_anonymous_migration"
    const val USER_ANONYMOUS_TO_REGISTERED_MIGRATED = "user.anonymous_to_registered_migrated"
    const val USER_REQUEST_EMAIL_CHANGE = "user.request_email_change"
    const val USER_EMAIL_UPDATED = "user.email_updated"
    const val USER_INACTIVITY_WARNING = "user.inactivity_warning"
    const val USER_DELETED = "user.deleted"
}
