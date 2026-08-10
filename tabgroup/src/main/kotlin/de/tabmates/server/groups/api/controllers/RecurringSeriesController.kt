package de.tabmates.server.groups.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.common.domain.type.RecurringSeriesId
import de.tabmates.server.groups.api.dto.CreateRecurringSeriesRequestDto
import de.tabmates.server.groups.api.dto.RecurringSeriesDto
import de.tabmates.server.groups.api.dto.SkipRecurringOccurrenceRequestDto
import de.tabmates.server.groups.api.dto.UpdateRecurringSeriesRequestDto
import de.tabmates.server.groups.api.mappers.toRecurringSeriesDto
import de.tabmates.server.groups.api.mappers.toRecurringTemplate
import de.tabmates.server.groups.service.RecurringSeriesService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

/**
 * Managing recurring schedules.
 *
 * Schedules are managed over REST while the entries they produce are written over the websocket.
 * That split is deliberate: creating a schedule is a rare, deliberate act with no offline queue
 * behind it, whereas entry writes are high-volume and need the ack contract.
 */
@RestController
@RequestMapping("api/recurring-series")
class RecurringSeriesController(
    private val recurringSeriesService: RecurringSeriesService,
) {
    @PostMapping
    fun createSeries(
        @RequestBody request: CreateRecurringSeriesRequestDto,
    ): RecurringSeriesDto =
        recurringSeriesService
            .createSeries(
                groupId = request.groupId,
                creatorId = requestedUserId,
                template = request.template.toRecurringTemplate(),
                seriesId = request.id,
            ).toRecurringSeriesDto()

    /** Applies a new template from a future date onwards, leaving earlier occurrences untouched. */
    @PatchMapping("{seriesId}")
    fun updateSeries(
        @PathVariable("seriesId") seriesId: RecurringSeriesId,
        @RequestBody request: UpdateRecurringSeriesRequestDto,
    ): RecurringSeriesDto =
        recurringSeriesService
            .updateThisAndFuture(
                seriesId = seriesId,
                actorUserId = requestedUserId,
                effectiveFrom = request.effectiveFrom,
                template = request.template.toRecurringTemplate(),
            ).toRecurringSeriesDto()

    /**
     * Skips one future occurrence. An occurrence that already exists is an ordinary entry and is
     * deleted through the entry endpoint instead.
     */
    @PostMapping("{seriesId}/exceptions")
    fun skipOccurrence(
        @PathVariable("seriesId") seriesId: RecurringSeriesId,
        @RequestBody request: SkipRecurringOccurrenceRequestDto,
    ) {
        recurringSeriesService.skipOccurrence(
            seriesId = seriesId,
            occurrenceDate = request.occurrenceDate,
            actorUserId = requestedUserId,
        )
    }

    @DeleteMapping("{seriesId}/exceptions/{occurrenceDate}")
    fun unskipOccurrence(
        @PathVariable("seriesId") seriesId: RecurringSeriesId,
        @PathVariable("occurrenceDate")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        occurrenceDate: LocalDate,
    ) {
        recurringSeriesService.unskipOccurrence(
            seriesId = seriesId,
            occurrenceDate = occurrenceDate,
            actorUserId = requestedUserId,
        )
    }

    /** Stops the schedule. Entries it already produced stay exactly as they are. */
    @DeleteMapping("{seriesId}")
    fun endSeries(
        @PathVariable("seriesId") seriesId: RecurringSeriesId,
    ) {
        recurringSeriesService.endSeries(
            seriesId = seriesId,
            actorUserId = requestedUserId,
        )
    }
}
