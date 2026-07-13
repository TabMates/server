package de.tabmates.server.groups.api.dto.ws

import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Wire-compatibility for the optional `exchangeRate` field: clients released before the field
 * existed omit it entirely, and same-currency entries from new clients send an explicit null.
 * Both must deserialize without error and land as a null rate.
 */
class NewTabEntryDtoJsonTest {
    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()

    private val groupId = UUID.randomUUID()
    private val paidByUserId = UUID.randomUUID()

    private fun expenseJson(extraFields: String = "") =
        """
        {
            "entryType": "EXPENSE",
            "groupId": "$groupId",
            "paidByUserId": "$paidByUserId",
            "title": "Dinner",
            "description": "",
            "amount": 42.00,
            "currency": "USD",
            $extraFields
            "entryDate": "2026-07-13",
            "splits": [
                {
                    "participantId": "$paidByUserId",
                    "split": { "type": "EQUAL" },
                    "resolvedAmount": 42.00
                }
            ]
        }
        """.trimIndent()

    @Test
    fun `payload without exchangeRate deserializes with null rate`() {
        val dto = mapper.readValue(expenseJson(), NewTabEntryDto::class.java) as NewTabEntryDto.Expense

        assertNull(dto.exchangeRate)
        assertEquals(groupId, dto.groupId)
    }

    @Test
    fun `payload with explicit null exchangeRate deserializes with null rate`() {
        val dto =
            mapper.readValue(
                expenseJson(extraFields = """"exchangeRate": null,"""),
                NewTabEntryDto::class.java,
            ) as NewTabEntryDto.Expense

        assertNull(dto.exchangeRate)
    }

    @Test
    fun `payload with exchangeRate deserializes the rate`() {
        val dto =
            mapper.readValue(
                expenseJson(extraFields = """"exchangeRate": 0.92345678,"""),
                NewTabEntryDto::class.java,
            ) as NewTabEntryDto.Expense

        assertEquals(0, BigDecimal("0.92345678").compareTo(dto.exchangeRate))
    }
}
