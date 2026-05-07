package de.tabmates.server.groups.api.dto

import de.tabmates.server.common.domain.type.GroupId
import java.time.Instant

data class GroupDto(
    val id: GroupId,
    val title: String,
    val description: String?,
    val defaultCurrencyCode: String,
    val participants: Set<GroupParticipantDto>,
    val creator: GroupParticipantDto,
    val inviteToken: String,
    val lastActivityAt: Instant,
    val createdAt: Instant,
)
