package de.tabmates.server.groups.domain.model

import de.tabmates.server.common.domain.type.GroupId
import java.time.Instant
import java.util.Currency

data class Group(
    val id: GroupId,
    val title: String,
    val description: String?,
    val defaultCurrency: Currency,
    val participants: Set<GroupParticipant>,
    val creator: GroupParticipant,
    val inviteToken: String,
    val lastActivityAt: Instant,
    val createdAt: Instant,
)
