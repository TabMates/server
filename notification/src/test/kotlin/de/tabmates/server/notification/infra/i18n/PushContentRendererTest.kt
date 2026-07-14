package de.tabmates.server.notification.infra.i18n

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class PushContentRendererTest {
    private val renderer = PushContentRenderer()

    private fun expenseAdded() =
        TabGroupEvent.EntryAdded(
            tabEntryId = UUID.randomUUID(),
            groupId = UUID.randomUUID(),
            groupName = "Rome Trip",
            entryKind = TabGroupEvent.EntryKind.EXPENSE,
            entryTitle = "Pizza",
            amount = BigDecimal("24.5"),
            currencyCode = "EUR",
            actorId = UUID.randomUUID(),
            actorUsername = "Anna",
            recipientUserIds = emptySet(),
        )

    private fun settlementUpdated(
        payer: String? = "Anna",
        payee: String? = "Bob",
    ) = TabGroupEvent.EntryUpdated(
        tabEntryId = UUID.randomUUID(),
        groupId = UUID.randomUUID(),
        groupName = "Rome Trip",
        entryKind = TabGroupEvent.EntryKind.SETTLEMENT,
        entryTitle = "Settlement",
        amount = BigDecimal("20.00"),
        currencyCode = "EUR",
        actorId = UUID.randomUUID(),
        actorUsername = "Anna",
        payerUsername = payer,
        payeeUsername = payee,
        recipientUserIds = emptySet(),
    )

    @Test
    fun `renders expense added in English with two-decimal amount`() {
        val content = renderer.render(expenseAdded(), Locale.ENGLISH)

        assertEquals("New expense in Rome Trip", content.title)
        assertEquals("""Anna added "Pizza" (24.50 EUR)""", content.body)
        assertEquals("expenses", content.channelId)
        assertEquals("entry_added", content.type)
    }

    @Test
    fun `renders expense added in German`() {
        val content = renderer.render(expenseAdded(), Locale.GERMAN)

        assertEquals("Neue Ausgabe in Rome Trip", content.title)
        assertEquals("""Anna hat "Pizza" (24.50 EUR) hinzugefügt""", content.body)
    }

    @Test
    fun `renders settlement update with payer and payee`() {
        val content = renderer.render(settlementUpdated(), Locale.ENGLISH)

        assertEquals("Settlement updated in Rome Trip", content.title)
        assertEquals("Anna updated a settlement: Anna → Bob (20.00 EUR)", content.body)
        assertEquals("settle_ups", content.channelId)
    }

    @Test
    fun `falls back to generic settlement body when payee is unknown`() {
        val content = renderer.render(settlementUpdated(payee = null), Locale.ENGLISH)

        assertEquals("Anna updated a settlement (20.00 EUR)", content.body)
    }

    @Test
    fun `renders participants joined with members channel`() {
        val event =
            TabGroupEvent.ParticipantsJoined(
                groupId = UUID.randomUUID(),
                groupName = "Rome Trip",
                actorId = UUID.randomUUID(),
                actorUsername = "Carol",
                joinedUserIds = setOf(UUID.randomUUID()),
                joinedUsernames = listOf("Carol"),
                recipientUserIds = emptySet(),
            )

        val english = renderer.render(event, Locale.ENGLISH)
        val german = renderer.render(event, Locale.GERMAN)

        assertEquals("New member in Rome Trip", english.title)
        assertEquals("Carol joined Rome Trip", english.body)
        assertEquals("members", english.channelId)
        assertEquals("Carol ist Rome Trip beigetreten", german.body)
    }

    @Test
    fun `unsupported locale falls back to English`() {
        assertEquals(Locale.ENGLISH, PushContentRenderer.resolveLocale("fr-FR"))
        assertEquals(Locale.GERMAN, PushContentRenderer.resolveLocale("de-AT"))

        val content = renderer.render(expenseAdded(), PushContentRenderer.resolveLocale("fr-FR"))
        assertEquals("New expense in Rome Trip", content.title)
    }
}
