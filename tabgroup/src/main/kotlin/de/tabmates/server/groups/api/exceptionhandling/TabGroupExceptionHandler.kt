package de.tabmates.server.groups.api.exceptionhandling

import de.tabmates.server.groups.domain.exception.CannotRemoveGroupCreatorException
import de.tabmates.server.groups.domain.exception.CannotRemoveSelfException
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidActivityRequestException
import de.tabmates.server.groups.domain.exception.InvalidInviteTokenException
import de.tabmates.server.groups.domain.exception.InvalidRecurringRuleException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.ParticipantIsNotPlaceholderException
import de.tabmates.server.groups.domain.exception.PlaceholderNotFoundException
import de.tabmates.server.groups.domain.exception.RecurringEntriesDisabledException
import de.tabmates.server.groups.domain.exception.RecurringSeriesNotFoundException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
import de.tabmates.server.groups.domain.exception.TooManyActiveSeriesException
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice
class TabGroupExceptionHandler {
    @ExceptionHandler(
        GroupNotFoundException::class,
        GroupParticipantNotFoundException::class,
        TabEntryNotFoundException::class,
        InvalidInviteTokenException::class,
        PlaceholderNotFoundException::class,
        RecurringSeriesNotFoundException::class,
    )
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onNotFound(e: Exception) =
        mapOf(
            "code" to "NOT_FOUND",
            "message" to e.message,
        )

    @ExceptionHandler(InvalidTabEntryException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalidTabEntry(e: InvalidTabEntryException) =
        mapOf(
            "code" to "INVALID_TAB_ENTRY",
            "message" to e.message,
        )

    @ExceptionHandler(InvalidActivityRequestException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalidActivityRequest(e: InvalidActivityRequestException) =
        mapOf(
            "code" to "INVALID_ACTIVITY_REQUEST",
            "message" to e.message,
        )

    @ExceptionHandler(ParticipantIsNotPlaceholderException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onParticipantIsNotPlaceholder(e: ParticipantIsNotPlaceholderException) =
        mapOf(
            "code" to "PARTICIPANT_NOT_PLACEHOLDER",
            "message" to e.message,
        )

    @ExceptionHandler(CannotRemoveGroupCreatorException::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onCannotRemoveGroupCreator(e: CannotRemoveGroupCreatorException) =
        mapOf(
            "code" to "CANNOT_REMOVE_GROUP_CREATOR",
            "message" to e.message,
        )

    @ExceptionHandler(CannotRemoveSelfException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onCannotRemoveSelf(e: CannotRemoveSelfException) =
        mapOf(
            "code" to "CANNOT_REMOVE_SELF",
            "message" to e.message,
        )

    @ExceptionHandler(InvalidRecurringRuleException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalidRecurringRule(e: InvalidRecurringRuleException) =
        mapOf(
            "code" to "INVALID_RECURRING_RULE",
            "message" to e.message,
        )

    /**
     * Distinct from [onInvalidRecurringRule] for the same reason [onRecurringEntriesDisabled] is:
     * the body is fine. The caller is at their limit, and the identical request succeeds once they
     * end a schedule — a conflict with account state, not a malformed template.
     *
     * That distinction is the whole point. A client cannot show "fix this field" and "you have 10 of
     * 10 schedules, end one" from a single code, and the two point at different screens. `limit` is
     * included so the message can name the number.
     */
    @ExceptionHandler(TooManyActiveSeriesException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onTooManyActiveSeries(e: TooManyActiveSeriesException) =
        mapOf(
            "code" to "TOO_MANY_ACTIVE_SERIES",
            "message" to e.message,
            "limit" to e.limit,
        )

    /**
     * Distinct from a 400: the request may well have been valid, the feature is simply switched off
     * in this environment, and retrying the same body later can succeed.
     */
    @ExceptionHandler(RecurringEntriesDisabledException::class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    fun onRecurringEntriesDisabled(e: RecurringEntriesDisabledException) =
        mapOf(
            "code" to "RECURRING_ENTRIES_DISABLED",
            "message" to e.message,
        )
}
