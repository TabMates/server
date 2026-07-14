package de.tabmates.server.notification.infra.deeplink

import de.tabmates.server.common.domain.type.GroupId
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

@Component
class DeepLinkBuilder(
    // Reuses the public web origin already configured for email links; the app registers
    // a deep link for "<origin>/groups/<groupId>" (TabMatesApp App.kt navDeepLink<GroupDetail>).
    @param:Value("\${tabmates.email.url}")
    private val baseUrl: String,
) {
    fun groupDeepLink(groupId: GroupId): String = "${baseUrl.trimEnd('/')}/groups/$groupId"
}
