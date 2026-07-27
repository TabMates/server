package de.tabmates.server.groups.api.dto

/** The field an [ActivityChangeDto] reports a before/after value for. See [ActivityTypeDto]. */
enum class ActivityChangeFieldDto {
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
