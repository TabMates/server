package de.tabmates.server.groups.api.exceptionhandling

import de.tabmates.server.groups.domain.exception.GroupNotFoundException
import de.tabmates.server.groups.domain.exception.GroupParticipantNotFoundException
import de.tabmates.server.groups.domain.exception.InvalidInviteTokenException
import de.tabmates.server.groups.domain.exception.InvalidTabEntryException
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
}
