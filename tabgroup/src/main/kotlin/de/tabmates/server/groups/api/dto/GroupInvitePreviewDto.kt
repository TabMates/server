package de.tabmates.server.groups.api.dto

data class GroupInvitePreviewDto(
    val groupName: String,
    val creatorUsername: String,
    val memberCount: Int,
    val claimablePlaceholders: List<GroupParticipantDto>,
)
