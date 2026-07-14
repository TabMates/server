package de.tabmates.server.notification.service

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import de.tabmates.server.notification.domain.model.DeviceToken
import de.tabmates.server.notification.domain.model.PushNotification
import de.tabmates.server.notification.domain.model.PushNotificationSendResult
import de.tabmates.server.notification.infra.database.entities.DeviceTokenEntity
import de.tabmates.server.notification.infra.database.entities.PlatformEntity
import de.tabmates.server.notification.infra.database.repositories.DeviceTokenRepository
import de.tabmates.server.notification.infra.deeplink.DeepLinkBuilder
import de.tabmates.server.notification.infra.i18n.PushContentRenderer
import de.tabmates.server.notification.infra.pushnotification.FirebasePushNotificationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PushNotificationServiceTest {
    private val deviceTokenRepository = mockk<DeviceTokenRepository>(relaxed = true)
    private val firebasePushNotificationService = mockk<FirebasePushNotificationService>(relaxed = true)

    private val service =
        PushNotificationService(
            deviceTokenRepository = deviceTokenRepository,
            firebasePushNotificationService = firebasePushNotificationService,
            pushContentRenderer = PushContentRenderer(),
            deepLinkBuilder = DeepLinkBuilder("https://tabmates.test/"),
        )

    private val actorId = UUID.randomUUID()
    private val englishUserId = UUID.randomUUID()
    private val germanUserId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()

    private fun entity(
        userId: UUID,
        token: String,
        locale: String,
    ) = DeviceTokenEntity(
        id = 1,
        userId = userId,
        token = token,
        platform = PlatformEntity.ANDROID,
        locale = locale,
    )

    private fun entryAdded() =
        TabGroupEvent.EntryAdded(
            tabEntryId = UUID.randomUUID(),
            groupId = groupId,
            groupName = "Rome Trip",
            entryKind = TabGroupEvent.EntryKind.EXPENSE,
            entryTitle = "Pizza",
            amount = BigDecimal("24.50"),
            currencyCode = "EUR",
            actorId = actorId,
            actorUsername = "Anna",
            recipientUserIds = setOf(actorId, englishUserId, germanUserId),
        )

    private fun allSucceed() {
        every { firebasePushNotificationService.sendNotification(any()) } answers {
            PushNotificationSendResult(
                succeeded = firstArg<PushNotification>().recipients,
                temporaryFailures = emptyList(),
                permanentFailures = emptyList(),
            )
        }
    }

    @Test
    fun `re-registering an existing token refreshes owner platform and locale`() {
        val existing = entity(userId = UUID.randomUUID(), token = "tok", locale = "en")
        val newOwner = UUID.randomUUID()
        val saved = slot<DeviceTokenEntity>()
        every { deviceTokenRepository.findByToken("tok") } returns existing
        every { deviceTokenRepository.save(capture(saved)) } answers { firstArg() }

        service.registerDevice(
            userId = newOwner,
            token = "tok",
            platform = DeviceToken.Platform.IOS,
            locale = "de",
        )

        assertEquals(newOwner, saved.captured.userId)
        assertEquals(PlatformEntity.IOS, saved.captured.platform)
        assertEquals("de", saved.captured.locale)
        // Known token: no FCM dry-run validation round trip.
        verify(exactly = 0) { firebasePushNotificationService.isValidToken(any()) }
    }

    @Test
    fun `excludes the actor's devices from the recipient lookup`() {
        allSucceed()
        every { deviceTokenRepository.findByUserIdIn(any()) } returns emptyList()

        service.sendTabGroupEventNotifications(entryAdded())

        verify {
            deviceTokenRepository.findByUserIdIn(
                match { actorId !in it && englishUserId in it && germanUserId in it },
            )
        }
        verify(exactly = 0) { firebasePushNotificationService.sendNotification(any()) }
    }

    @Test
    fun `sends one localized notification per locale group`() {
        allSucceed()
        every { deviceTokenRepository.findByUserIdIn(any()) } returns
            listOf(
                entity(englishUserId, "tok-en", "en"),
                entity(germanUserId, "tok-de", "de"),
            )

        service.sendTabGroupEventNotifications(entryAdded())

        val notifications = mutableListOf<PushNotification>()
        verify(exactly = 2) { firebasePushNotificationService.sendNotification(capture(notifications)) }

        val english = notifications.first { it.recipients.single().token == "tok-en" }
        val german = notifications.first { it.recipients.single().token == "tok-de" }
        assertEquals("New expense in Rome Trip", english.title)
        assertEquals("Neue Ausgabe in Rome Trip", german.title)
        notifications.forEach { notification ->
            assertEquals("expenses", notification.channelId)
            assertEquals("https://tabmates.test/groups/$groupId", notification.data["deepLink"])
            assertEquals("entry_added", notification.data["type"])
            assertEquals(groupId.toString(), notification.data["groupId"])
        }
    }

    @Test
    fun `does nothing when the actor is the only recipient`() {
        service.sendTabGroupEventNotifications(
            entryAdded().copy(recipientUserIds = setOf(actorId)),
        )

        verify(exactly = 0) { deviceTokenRepository.findByUserIdIn(any()) }
        verify(exactly = 0) { firebasePushNotificationService.sendNotification(any()) }
    }

    @Test
    fun `settlement notifications use the settle_ups channel`() {
        allSucceed()
        every { deviceTokenRepository.findByUserIdIn(any()) } returns
            listOf(entity(englishUserId, "tok-en", "en"))

        service.sendTabGroupEventNotifications(
            TabGroupEvent.EntryAdded(
                tabEntryId = UUID.randomUUID(),
                groupId = groupId,
                groupName = "Rome Trip",
                entryKind = TabGroupEvent.EntryKind.SETTLEMENT,
                entryTitle = "Settlement",
                amount = BigDecimal("20.00"),
                currencyCode = "EUR",
                actorId = actorId,
                actorUsername = "Anna",
                payerUsername = "Anna",
                payeeUsername = "Bob",
                recipientUserIds = setOf(actorId, englishUserId),
            ),
        )

        val notification = slot<PushNotification>()
        verify { firebasePushNotificationService.sendNotification(capture(notification)) }
        assertEquals("settle_ups", notification.captured.channelId)
        assertTrue(notification.captured.message.contains("Anna → Bob"))
    }
}
