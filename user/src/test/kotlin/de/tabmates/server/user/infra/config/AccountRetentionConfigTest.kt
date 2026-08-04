package de.tabmates.server.user.infra.config

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AccountRetentionConfigTest {
    private fun config(
        inactivityThresholdDays: Long = 730,
        warningLeadTimeDays: Long = 30,
        warningBatchSize: Int = 50,
        deletionBatchSize: Int = 200,
    ) = AccountRetentionConfig(
        enabled = true,
        inactivityThresholdDays = inactivityThresholdDays,
        warningLeadTimeDays = warningLeadTimeDays,
        warningBatchSize = warningBatchSize,
        deletionBatchSize = deletionBatchSize,
    )

    @Test
    fun `the shipped defaults validate`() {
        AccountRetentionConfig().validate()
    }

    @Test
    fun `a zero threshold aborts startup`() {
        // deleteCutoff would be `now`, and every account ever created is "dormant since before now".
        val e = assertFailsWith<IllegalStateException> { config(inactivityThresholdDays = 0).validate() }

        assertEquals(true, e.message?.contains("inactivity-threshold-days"))
    }

    @Test
    fun `a negative threshold aborts startup`() {
        assertFailsWith<IllegalStateException> { config(inactivityThresholdDays = -1).validate() }
    }

    @Test
    fun `a lead time at or beyond the threshold aborts startup`() {
        // warnCutoff would land on or after `now`, matching every account that is not yet overdue.
        val e =
            assertFailsWith<IllegalStateException> {
                config(inactivityThresholdDays = 730, warningLeadTimeDays = 730).validate()
            }

        assertEquals(true, e.message?.contains("warning-lead-time-days"))
        assertFailsWith<IllegalStateException> {
            config(inactivityThresholdDays = 730, warningLeadTimeDays = 900).validate()
        }
    }

    @Test
    fun `a negative lead time aborts startup`() {
        assertFailsWith<IllegalStateException> { config(warningLeadTimeDays = -1).validate() }
    }

    @Test
    fun `warning on the day of deletion is allowed`() {
        // One day of grace is pointless but coherent; only inversion is a misconfiguration.
        config(inactivityThresholdDays = 730, warningLeadTimeDays = 729).validate()
    }

    @Test
    fun `a non-positive batch size aborts startup`() {
        assertFailsWith<IllegalStateException> { config(warningBatchSize = 0).validate() }
        assertFailsWith<IllegalStateException> { config(deletionBatchSize = 0).validate() }
    }
}
