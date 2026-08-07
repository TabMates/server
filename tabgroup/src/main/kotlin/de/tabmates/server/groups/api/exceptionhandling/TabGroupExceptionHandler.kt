package de.tabmates.server.groups.api.exceptionhandling

import de.tabmates.server.groups.domain.exception.CannotRemoveGroupCreatorException
import de.tabmates.server.groups.domain.exception.CannotRemoveSelfException
import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidActivityRequestException
import de.tabmates.server.groups.domain.exception.InvalidInviteTokenException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
import de.tabmates.server.groups.domain.exception.ParticipantIsNotPlaceholderException
import de.tabmates.server.groups.domain.exception.PlaceholderNotFoundException
import de.tabmates.server.groups.domain.exception.TabEntryNotFoundException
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
}
