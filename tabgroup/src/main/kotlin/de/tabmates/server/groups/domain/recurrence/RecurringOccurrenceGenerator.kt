package de.tabmates.server.groups.domain.recurrence

import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import java.time.LocalDate
import java.time.YearMonth

/**
 * Turns a recurrence rule into the calendar dates it should produce.
 *
 * Pure by design: no Spring, no persistence, no clock. Whoever calls it has already decided what
 * "today" means, which keeps every timezone question out of the date arithmetic and makes the whole
 * thing unit-testable without a context.
 */
object RecurringOccurrenceGenerator {
    /**
     * The date of the zero-based [slotIndex]th occurrence of a rule anchored at [anchorDate].
     *
     * Always computed fresh from [anchorDate] rather than by stepping off the previous occurrence.
     * That is the whole trick for monthly rules: `LocalDate.plusMonths` clamps to the month it lands
     * on, so chaining Jan 31 → Feb 28 → Mar 28 would ratchet the day down permanently after the
     * first short month and never recover the 31st. Recomputing from the anchor each time means
     * February borrows the day and March gives it straight back.
     */
    fun occurrenceDateForSlot(
        frequency: RecurrenceFrequency,
        interval: Int,
        anchorDate: LocalDate,
        slotIndex: Int,
    ): LocalDate {
        require(interval > 0) { "interval must be positive, was $interval" }
        require(slotIndex >= 0) { "slotIndex must not be negative, was $slotIndex" }

        val steps = interval.toLong() * slotIndex
        return when (frequency) {
            RecurrenceFrequency.DAILY -> anchorDate.plusDays(steps)
            RecurrenceFrequency.WEEKLY -> anchorDate.plusWeeks(steps)
            RecurrenceFrequency.MONTHLY -> clampedMonthsFromAnchor(anchorDate, steps)
            RecurrenceFrequency.YEARLY -> clampedMonthsFromAnchor(anchorDate, steps * MONTHS_PER_YEAR)
        }
    }

    /**
     * The occurrences a rule owes, starting at [fromSlotIndex] and running no further than [asOf].
     *
     * Two independent bounds keep any single run finite. [maxOccurrences] stops a daily rule from
     * emitting a huge burst, and [maxMonths] stops a monthly or yearly rule that has sat dormant for
     * years from doing the same; whichever is reached first ends the batch and reports
     * [MaterializationBatch.moreDue] so the next run continues from the returned cursor.
     *
     * Dates in [exceptionDates] are left out of the result but still consume their slot, so skipping
     * one occurrence of a twelve-occurrence rule leaves eleven entries rather than shifting the end
     * of the series a month later.
     */
    @Suppress("LongParameterList")
    fun nextBatch(
        frequency: RecurrenceFrequency,
        interval: Int,
        anchorDate: LocalDate,
        untilDate: LocalDate?,
        occurrenceCount: Int?,
        fromSlotIndex: Int,
        asOf: LocalDate,
        exceptionDates: Set<LocalDate>,
        maxOccurrences: Int,
        maxMonths: Long,
    ): MaterializationBatch {
        require(maxOccurrences > 0) { "maxOccurrences must be positive, was $maxOccurrences" }
        require(maxMonths > 0) { "maxMonths must be positive, was $maxMonths" }

        // Anchored on where this run starts, not on the rule's own start date, so a series resuming
        // after a capped run gets a fresh window instead of one that expired long ago.
        val windowEnd =
            occurrenceDateForSlot(frequency, interval, anchorDate, fromSlotIndex)
                .plusMonths(maxMonths)

        val dates = mutableListOf<LocalDate>()
        var slotIndex = fromSlotIndex
        var seriesExhausted = false
        var moreDue = false

        while (true) {
            if (occurrenceCount != null && slotIndex >= occurrenceCount) {
                seriesExhausted = true
                break
            }

            val date = occurrenceDateForSlot(frequency, interval, anchorDate, slotIndex)

            if (untilDate != null && date > untilDate) {
                seriesExhausted = true
                break
            }
            // Not due yet. Nothing is being left behind, so this is not a capped run.
            if (date > asOf) {
                break
            }
            if (date > windowEnd || dates.size >= maxOccurrences) {
                moreDue = true
                break
            }

            slotIndex++
            if (date !in exceptionDates) {
                dates.add(date)
            }
        }

        return MaterializationBatch(
            occurrenceDates = dates,
            nextSlotIndex = slotIndex,
            seriesExhausted = seriesExhausted,
            moreDue = moreDue,
        )
    }

    /**
     * [anchorDate] moved [monthsToAdd] months, keeping its day of the month where the target month
     * is long enough and clamping to that month's last day where it is not.
     */
    private fun clampedMonthsFromAnchor(
        anchorDate: LocalDate,
        monthsToAdd: Long,
    ): LocalDate {
        val targetMonth = YearMonth.from(anchorDate).plusMonths(monthsToAdd)
        return targetMonth.atDay(minOf(anchorDate.dayOfMonth, targetMonth.lengthOfMonth()))
    }

    private const val MONTHS_PER_YEAR = 12L
}

/**
 * What a single materialization run should write, and where the next run picks up.
 *
 * @param occurrenceDates the dates to materialize, in ascending order, excluding skipped ones
 * @param nextSlotIndex the new slot cursor, counting skipped occurrences as consumed
 * @param seriesExhausted the rule reached its own `until`/`count` limit and will never produce again
 * @param moreDue occurrences are already due but were held back by this run's caps
 */
data class MaterializationBatch(
    val occurrenceDates: List<LocalDate>,
    val nextSlotIndex: Int,
    val seriesExhausted: Boolean,
    val moreDue: Boolean,
)
