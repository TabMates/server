package de.tabmates.server.groups.infra.snapshot

import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SplitsSnapshotCodecTest {
    @Test
    fun `parse blank string returns empty list`() {
        assertTrue(SplitsSnapshotCodec.parse("").isEmpty())
        assertTrue(SplitsSnapshotCodec.parse("   ").isEmpty())
    }

    @Test
    fun `parse empty json array returns empty list`() {
        assertTrue(SplitsSnapshotCodec.parse("[]").isEmpty())
    }

    @Test
    fun `parse valid json round-trips through write`() {
        val original =
            listOf(
                SplitSnapshotData(
                    participantId = UUID.randomUUID().toString(),
                    splitType = "EQUAL",
                    value = BigDecimal("0"),
                    resolvedAmount = BigDecimal("10.00"),
                ),
                SplitSnapshotData(
                    participantId = UUID.randomUUID().toString(),
                    splitType = "PERCENTAGE",
                    value = BigDecimal("50"),
                    resolvedAmount = BigDecimal("5.00"),
                ),
            )

        val parsed = SplitsSnapshotCodec.parse(SplitsSnapshotCodec.write(original))

        assertEquals(original.size, parsed.size)
        assertEquals(original[0].participantId, parsed[0].participantId)
        assertEquals(original[0].splitType, parsed[0].splitType)
        assertEquals(0, original[0].resolvedAmount.compareTo(parsed[0].resolvedAmount))
        assertEquals(original[1].participantId, parsed[1].participantId)
    }

    @Test
    fun `swapping a participantId only affects matching entry`() {
        val keepId = UUID.randomUUID().toString()
        val oldId = UUID.randomUUID().toString()
        val newId = UUID.randomUUID().toString()

        val snapshots =
            listOf(
                SplitSnapshotData(keepId, "EQUAL", BigDecimal("0"), BigDecimal("10.00")),
                SplitSnapshotData(oldId, "EQUAL", BigDecimal("0"), BigDecimal("10.00")),
            )

        val rewritten =
            snapshots.map { if (it.participantId == oldId) it.copy(participantId = newId) else it }

        val parsed = SplitsSnapshotCodec.parse(SplitsSnapshotCodec.write(rewritten))
        assertEquals(keepId, parsed[0].participantId)
        assertEquals(newId, parsed[1].participantId)
    }
}
