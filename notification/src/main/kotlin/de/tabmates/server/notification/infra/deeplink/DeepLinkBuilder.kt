package de.tabmates.server.notification.infra.deeplink

import de.tabmates.server.common.domain.type.GroupId
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder

@Component
class DeepLinkBuilder(
    // Public web host where users land. The app registers a deep link for
    // "<origin>/groups/<groupId>" (TabMatesApp App.kt navDeepLink<GroupDetail>); when the app
    // isn't installed the web client at the same origin handles it. Decoupled from the API host.
    @param:Value("\${tabmates.public-base-url}")
    private val baseUrl: String,
) {
    fun groupDeepLink(groupId: GroupId): String =
        UriComponentsBuilder
            .fromUriString(baseUrl.trimEnd('/'))
            .pathSegment("groups", groupId.toString())
            .build()
            .encode()
            .toUriString()
}
