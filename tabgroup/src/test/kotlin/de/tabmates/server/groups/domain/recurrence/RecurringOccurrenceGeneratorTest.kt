package de.tabmates.server.groups.domain.recurrence

import de.tabmates.server.groups.domain.model.RecurrenceFrequency
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The date arithmetic behind recurring entries. Everything downstream trusts these dates, and a
 * wrong one silently books money on the wrong day, so this suite is deliberately exhaustive about
 * month-length edge cases and about the two caps that bound a single materialization run.
 */
class RecurringOccurrenceGeneratorTest {
    private val defaultMaxOccurrences = 200
    private val defaultMaxMonths = 24L

    // region monthly and yearly clamping

    @Test
    fun `monthly anchored on the 31st borrows a day in February and gives it straight back`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.MONTHLY,
                anchorDate = LocalDate.of(2026, 1, 31),
                asOf = LocalDate.of(2026, 4, 30),
            )

        // The regression this whole helper exists for: stepping off the previous occurrence would
        // clamp to Feb 28 and then never recover the 31st, giving Mar 28 and Apr 28.
        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2026, 3, 31),
                LocalDate.of(2026, 4, 30),
            ),
            batch.occurrenceDates,
        )
    }

    @Test
    fun `monthly anchored on the 31st clamps to 29 February in a leap year`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.MONTHLY,
                anchorDate = LocalDate.of(2028, 1, 31),
                asOf = LocalDate.of(2028, 3, 31),
            )

        assertEquals(
            listOf(
                LocalDate.of(2028, 1, 31),
                LocalDate.of(2028, 2, 29),
                LocalDate.of(2028, 3, 31),
            ),
            batch.occurrenceDates,
        )
    }

    @Test
    fun `monthly anchored on 29 February falls on the 28th in a non-leap year`() {
        val date =
            RecurringOccurrenceGenerator.occurrenceDateForSlot(
                frequency = RecurrenceFrequency.MONTHLY,
                interval = 12,
                anchorDate = LocalDate.of(2028, 2, 29),
                slotIndex = 1,
            )

        assertEquals(LocalDate.of(2029, 2, 28), date)
    }

    @Test
    fun `yearly anchored on 29 February falls on the 28th in a non-leap year and recovers later`() {
        val anchor = LocalDate.of(2028, 2, 29)

        assertEquals(
            LocalDate.of(2029, 2, 28),
            RecurringOccurrenceGenerator.occurrenceDateForSlot(RecurrenceFrequency.YEARLY, 1, anchor, 1),
        )
        assertEquals(
            LocalDate.of(2032, 2, 29),
            RecurringOccurrenceGenerator.occurrenceDateForSlot(RecurrenceFrequency.YEARLY, 1, anchor, 4),
        )
    }

    @Test
    fun `monthly honours the interval`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.MONTHLY,
                interval = 3,
                anchorDate = LocalDate.of(2026, 1, 15),
                asOf = LocalDate.of(2026, 7, 15),
            )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 15),
                LocalDate.of(2026, 4, 15),
                LocalDate.of(2026, 7, 15),
            ),
            batch.occurrenceDates,
        )
    }

    // endregion

    // region daily and weekly

    @Test
    fun `daily with interval one produces consecutive days`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                asOf = LocalDate.of(2026, 1, 4),
            )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 1, 2),
                LocalDate.of(2026, 1, 3),
                LocalDate.of(2026, 1, 4),
            ),
            batch.occurrenceDates,
        )
    }

    @Test
    fun `daily honours the interval`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                interval = 3,
                anchorDate = LocalDate.of(2026, 1, 1),
                asOf = LocalDate.of(2026, 1, 8),
            )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 1, 4),
                LocalDate.of(2026, 1, 7),
            ),
            batch.occurrenceDates,
        )
    }

    @Test
    fun `weekly with interval two lands fortnightly on the anchor weekday`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.WEEKLY,
                interval = 2,
                anchorDate = LocalDate.of(2026, 1, 2),
                asOf = LocalDate.of(2026, 1, 30),
            )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 2),
                LocalDate.of(2026, 1, 16),
                LocalDate.of(2026, 1, 30),
            ),
            batch.occurrenceDates,
        )
    }

    // endregion

    // region end conditions

    @Test
    fun `until date is inclusive and exhausts the series`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                untilDate = LocalDate.of(2026, 1, 5),
                asOf = LocalDate.of(2026, 12, 31),
            )

        assertEquals(LocalDate.of(2026, 1, 5), batch.occurrenceDates.last())
        assertEquals(5, batch.occurrenceDates.size)
        assertTrue(batch.seriesExhausted)
        assertFalse(batch.moreDue)
    }

    @Test
    fun `occurrence count produces exactly that many and exhausts the series`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                occurrenceCount = 3,
                asOf = LocalDate.of(2026, 12, 31),
            )

        assertEquals(3, batch.occurrenceDates.size)
        assertEquals(3, batch.nextSlotIndex)
        assertTrue(batch.seriesExhausted)
        // Reaching its own limit is the series finishing, not a capped run.
        assertFalse(batch.moreDue)
    }

    @Test
    fun `a rule with no end condition is bounded only by the run`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                asOf = LocalDate.of(2026, 1, 5),
            )

        assertEquals(5, batch.occurrenceDates.size)
        assertFalse(batch.seriesExhausted)
        assertFalse(batch.moreDue)
    }

    @Test
    fun `a cursor already past the occurrence count yields nothing and reports exhausted`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                occurrenceCount = 3,
                fromSlotIndex = 3,
                asOf = LocalDate.of(2026, 12, 31),
            )

        assertTrue(batch.occurrenceDates.isEmpty())
        assertEquals(3, batch.nextSlotIndex)
        assertTrue(batch.seriesExhausted)
    }

    @Test
    fun `a series starting in the future yields nothing yet`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.MONTHLY,
                anchorDate = LocalDate.of(2026, 9, 1),
                asOf = LocalDate.of(2026, 8, 10),
            )

        assertTrue(batch.occurrenceDates.isEmpty())
        assertEquals(0, batch.nextSlotIndex)
        assertFalse(batch.seriesExhausted)
        assertFalse(batch.moreDue)
    }

    // endregion

    // region exceptions

    @Test
    fun `a skipped date is left out but still consumes its slot`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                occurrenceCount = 5,
                exceptionDates = setOf(LocalDate.of(2026, 1, 3)),
                asOf = LocalDate.of(2026, 12, 31),
            )

        // Four entries, not five — and the series still ends after its fifth slot rather than
        // running a day longer to make up for the skip.
        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 1, 2),
                LocalDate.of(2026, 1, 4),
                LocalDate.of(2026, 1, 5),
            ),
            batch.occurrenceDates,
        )
        assertEquals(5, batch.nextSlotIndex)
        assertTrue(batch.seriesExhausted)
    }

    // endregion

    // region caps

    @Test
    fun `the occurrence cap holds dates back and reports more due`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = LocalDate.of(2026, 1, 1),
                asOf = LocalDate.of(2026, 12, 31),
                maxOccurrences = 10,
            )

        assertEquals(10, batch.occurrenceDates.size)
        assertEquals(10, batch.nextSlotIndex)
        assertTrue(batch.moreDue)
        assertFalse(batch.seriesExhausted)
    }

    @Test
    fun `the month window holds back a long dormant monthly rule`() {
        val batch =
            batch(
                frequency = RecurrenceFrequency.MONTHLY,
                anchorDate = LocalDate.of(2020, 1, 1),
                asOf = LocalDate.of(2026, 8, 10),
            )

        // Six and a half years are due, but one run walks only the 24-month window: Jan 2020
        // through Jan 2022 inclusive. The occurrence cap never comes into it.
        assertEquals(25, batch.occurrenceDates.size)
        assertEquals(LocalDate.of(2022, 1, 1), batch.occurrenceDates.last())
        assertTrue(batch.moreDue)
        assertFalse(batch.seriesExhausted)
    }

    @Test
    fun `resuming from a capped run continues without gap or repeat`() {
        val anchor = LocalDate.of(2026, 1, 1)
        val asOf = LocalDate.of(2026, 1, 20)

        val first =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = anchor,
                asOf = asOf,
                maxOccurrences = 8,
            )
        val second =
            batch(
                frequency = RecurrenceFrequency.DAILY,
                anchorDate = anchor,
                asOf = asOf,
                fromSlotIndex = first.nextSlotIndex,
            )

        assertTrue(first.moreDue)
        assertFalse(second.moreDue)
        assertEquals(
            batch(RecurrenceFrequency.DAILY, anchorDate = anchor, asOf = asOf).occurrenceDates,
            first.occurrenceDates + second.occurrenceDates,
        )
    }

    // endregion

    @Suppress("LongParameterList")
    private fun batch(
        frequency: RecurrenceFrequency,
        interval: Int = 1,
        anchorDate: LocalDate,
        untilDate: LocalDate? = null,
        occurrenceCount: Int? = null,
        fromSlotIndex: Int = 0,
        asOf: LocalDate,
        exceptionDates: Set<LocalDate> = emptySet(),
        maxOccurrences: Int = defaultMaxOccurrences,
        maxMonths: Long = defaultMaxMonths,
    ) = RecurringOccurrenceGenerator.nextBatch(
        frequency = frequency,
        interval = interval,
        anchorDate = anchorDate,
        untilDate = untilDate,
        occurrenceCount = occurrenceCount,
        fromSlotIndex = fromSlotIndex,
        asOf = asOf,
        exceptionDates = exceptionDates,
        maxOccurrences = maxOccurrences,
        maxMonths = maxMonths,
    )
}
