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

/** `tabmates.recurring-entries.enabled` is off in this environment. */
class RecurringEntriesDisabledException(
    message: String = "Recurring entries are not enabled",
) : RuntimeException(message)
