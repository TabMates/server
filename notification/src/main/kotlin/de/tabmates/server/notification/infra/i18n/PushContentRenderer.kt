package de.tabmates.server.notification.infra.i18n

import de.tabmates.server.common.domain.events.tabgroup.TabGroupEvent
import org.springframework.context.support.ResourceBundleMessageSource
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

data class RenderedPushContent(
    val title: String,
    val body: String,
    val channelId: String,
    val type: String,
)

@Component
class PushContentRenderer {
    // Own bundle instead of the application MessageSource: fallbackToSystemLocale must be off,
    // otherwise an unsupported requested locale would resolve to the server's OS locale
    // instead of the English default bundle.
    private val messages =
        ResourceBundleMessageSource().apply {
            setBasename("push-messages")
            setDefaultEncoding("UTF-8")
            setFallbackToSystemLocale(false)
        }

    fun render(
        event: TabGroupEvent,
        locale: Locale,
    ): RenderedPushContent {
        return when (event) {
            is TabGroupEvent.EntryAdded -> {
                renderEntry(
                    action = "entry_added",
                    kind = event.entryKind,
                    groupName = event.groupName,
                    actorUsername = event.actorUsername,
                    entryTitle = event.entryTitle,
                    amount = event.amount,
                    currencyCode = event.currencyCode,
                    payerUsername = event.payerUsername,
                    payeeUsername = event.payeeUsername,
                    locale = locale,
                )
            }

            is TabGroupEvent.EntryUpdated -> {
                renderEntry(
                    action = "entry_updated",
                    kind = event.entryKind,
                    groupName = event.groupName,
                    actorUsername = event.actorUsername,
                    entryTitle = event.entryTitle,
                    amount = event.amount,
                    currencyCode = event.currencyCode,
                    payerUsername = event.payerUsername,
                    payeeUsername = event.payeeUsername,
                    locale = locale,
                )
            }

            is TabGroupEvent.EntryDeleted -> {
                renderEntry(
                    action = "entry_deleted",
                    kind = event.entryKind,
                    groupName = event.groupName,
                    actorUsername = event.actorUsername,
                    entryTitle = event.entryTitle,
                    amount = event.amount,
                    currencyCode = event.currencyCode,
                    payerUsername = event.payerUsername,
                    payeeUsername = event.payeeUsername,
                    locale = locale,
                )
            }

            is TabGroupEvent.ParticipantsJoined -> {
                RenderedPushContent(
                    title = message("push.participants_joined.title", arrayOf(event.groupName), locale),
                    body =
                        message(
                            "push.participants_joined.body",
                            arrayOf(event.joinedUsernames.joinToString(", "), event.groupName),
                            locale,
                        ),
                    channelId = CHANNEL_MEMBERS,
                    type = "participants_joined",
                )
            }

            is TabGroupEvent.ParticipantRemoved -> {
                RenderedPushContent(
                    title = message("push.participant_removed.title", arrayOf(event.groupName), locale),
                    body =
                        message(
                            "push.participant_removed.body",
                            arrayOf(event.actorUsername, event.removedUsername, event.groupName),
                            locale,
                        ),
                    channelId = CHANNEL_MEMBERS,
                    type = "participant_removed",
                )
            }

            // Second-person copy, which is only correct because this event goes to the removed
            // user alone — see TabGroupEvent.RemovedFromGroup.
            is TabGroupEvent.RemovedFromGroup -> {
                RenderedPushContent(
                    title = message("push.removed_from_group.title", arrayOf(event.groupName), locale),
                    body =
                        message(
                            "push.removed_from_group.body",
                            arrayOf(event.actorUsername, event.groupName),
                            locale,
                        ),
                    channelId = CHANNEL_MEMBERS,
                    type = "removed_from_group",
                )
            }
        }
    }

    private fun renderEntry(
        action: String,
        kind: TabGroupEvent.EntryKind,
        groupName: String,
        actorUsername: String,
        entryTitle: String,
        amount: BigDecimal,
        currencyCode: String,
        payerUsername: String?,
        payeeUsername: String?,
        locale: Locale,
    ): RenderedPushContent {
        val kindKey =
            when (kind) {
                TabGroupEvent.EntryKind.EXPENSE -> "expense"
                TabGroupEvent.EntryKind.INCOME -> "income"
                TabGroupEvent.EntryKind.SETTLEMENT -> "settlement"
            }
        // Fixed dot-decimal money format regardless of message locale; MessageFormat would
        // otherwise apply locale-specific number formatting to a raw BigDecimal arg.
        val formattedAmount = amount.setScale(2, RoundingMode.HALF_UP).toPlainString()

        val body =
            when {
                kind != TabGroupEvent.EntryKind.SETTLEMENT -> {
                    message(
                        "push.$action.$kindKey.body",
                        arrayOf(actorUsername, entryTitle, formattedAmount, currencyCode),
                        locale,
                    )
                }

                payerUsername != null && payeeUsername != null -> {
                    message(
                        "push.$action.$kindKey.body",
                        arrayOf(actorUsername, payerUsername, payeeUsername, formattedAmount, currencyCode),
                        locale,
                    )
                }

                else -> {
                    message(
                        "push.$action.$kindKey.body.generic",
                        arrayOf(actorUsername, formattedAmount, currencyCode),
                        locale,
                    )
                }
            }

        return RenderedPushContent(
            title = message("push.$action.$kindKey.title", arrayOf(groupName), locale),
            body = body,
            channelId =
                when (kind) {
                    TabGroupEvent.EntryKind.EXPENSE,
                    TabGroupEvent.EntryKind.INCOME,
                    -> CHANNEL_EXPENSES

                    TabGroupEvent.EntryKind.SETTLEMENT -> CHANNEL_SETTLE_UPS
                },
            type = action,
        )
    }

    private fun message(
        key: String,
        args: Array<Any>,
        locale: Locale,
    ): String = messages.getMessage(key, args, locale)

    companion object {
        // Cross-repo contract: must match the Android app's notification channel ids
        // (TabMatesApp androidApp/.../NotificationChannels.kt). A mismatch silently falls
        // back to the app's default channel.
        private const val CHANNEL_EXPENSES = "expenses"
        private const val CHANNEL_SETTLE_UPS = "settle_ups"
        private const val CHANNEL_MEMBERS = "members"

        /**
         * Only English and German content exists; any other registered tag falls back to
         * English (the default bundle).
         */
        fun resolveLocale(languageTag: String): Locale =
            if (Locale.forLanguageTag(languageTag).language == "de") Locale.GERMAN else Locale.ENGLISH
    }
}
