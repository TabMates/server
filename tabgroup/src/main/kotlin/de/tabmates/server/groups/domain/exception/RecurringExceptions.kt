package de.tabmates.server.groups.domain.exception

/** No series with that id, or it belongs to a group the caller is not in. */
class RecurringSeriesNotFoundException(
    message: String = "Recurring series not found",
) : RuntimeException(message)

/**
 * The template or schedule is not something the server will store.
 *
 * [cause] carries the shared validator's own exception where one exists, so restating its complaint
 * under this error code does not throw away where it came from.
 */
class InvalidRecurringRuleException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The caller already holds [limit] active schedules.
 *
 * Deliberately not an [InvalidRecurringRuleException]: the template is fine, the account is full.
 * The two send a member to different screens — one back to the form to fix a field, the other to
 * their list of schedules to end one — so they cannot share an error code. [limit] is carried so the
 * refusal can name the number rather than being a bare no.
 */
class TooManyActiveSeriesException(
    val limit: Int,
) : RuntimeException(
        "at most $limit active recurring series are allowed per member; end one before creating another",
    )

/** `tabmates.recurring-entries.enabled` is off in this environment. */
class RecurringEntriesDisabledException(
    message: String = "Recurring entries are not enabled",
) : RuntimeException(message)
