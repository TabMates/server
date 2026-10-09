package de.tabmates.server.groups.infra.database.entities.types

/**
 * Persistence-layer counterpart of `RecurrenceFrequency`, kept separate for the same reason
 * [EntryTypeDatabase] is: the stored vocabulary is a schema contract with a `CHECK` constraint
 * behind it, and renaming a domain enum constant should never silently rewrite what is in the
 * database.
 */
enum class RecurrenceFrequencyDatabase {
    DAILY,
    WEEKLY,
    MONTHLY,
    YEARLY,
}
