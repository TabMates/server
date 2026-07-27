package de.tabmates.server.groups.infra.database.entities.types

/**
 * The field a `group_activity_change` row reports a before/after value for.
 *
 * [PAID_BY] / [RECEIVED_BY] carry raw user ids, not names — the client resolves display names from
 * its own participant table, so a rename never makes an old activity row lie.
 *
 * [SPLITS] is a flag, not a diff: it is written with null/null and only says "the split
 * distribution changed". Per-participant detail is deliberately withheld; the entry snapshot in
 * `tab_entry_history` remains the place to reconstruct exact splits.
 */
enum class ActivityChangeField {
    TITLE,
    DESCRIPTION,
    AMOUNT,
    CURRENCY,
    EXCHANGE_RATE,
    ENTRY_DATE,
    PAID_BY,
    RECEIVED_BY,
    SPLITS,
    DEFAULT_CURRENCY,
}
