package de.tabmates.server.groups.api.controllers

import de.tabmates.server.common.api.util.requestedUserId
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.api.dto.AddNewParticipantToGroupDto
import de.tabmates.server.groups.api.dto.AddParticipantToGroupDto
import de.tabmates.server.groups.api.dto.CreateGroupRequestDto
import de.tabmates.server.groups.api.dto.GroupDto
import de.tabmates.server.groups.api.dto.GroupInvitePreviewDto
import de.tabmates.server.groups.api.dto.JoinGroupWithInviteTokenDto
import de.tabmates.server.groups.api.dto.TabEntryDto
import de.tabmates.server.groups.api.dto.UpdateGroupRequestDto
import de.tabmates.server.groups.api.mappers.toGroupDto
import de.tabmates.server.groups.service.GroupService
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.http.HttpStatus
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.time.LocalDate

@Validated
@RestController
@RequestMapping("/api/group")
class GroupController(
    private val groupService: GroupService,
) {
    @GetMapping("{groupId}/tab-entries")
    fun getTabEntriesForGroup(
        @PathVariable("groupId") groupId: GroupId,
        @RequestParam("beforeDate", required = false) beforeDate: LocalDate? = null,
        @RequestParam("beforeCreatedAt", required = false) beforeCreatedAt: Instant? = null,
        @RequestParam("pageSize", required = false)
        @Min(1)
        @Max(200)
        pageSize: Int = DEFAULT_TAB_ENTRIES_PAGE_SIZE,
    ): List<TabEntryDto> {
        // Authorization: verify the requesting user is a member of this group
        groupService.getGroupById(groupId, requestedUserId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

        return groupService.getTabEntries(
            groupId = groupId,
            beforeDate = beforeDate,
            beforeCreatedAt = beforeCreatedAt,
            pageSize = pageSize,
        )
    }

    @GetMapping("{groupId}")
    fun getGroup(
        @PathVariable("groupId") groupId: GroupId,
    ): GroupDto {
        return groupService
            .getGroupById(
                groupId = groupId,
                requestedUserId = requestedUserId,
            )?.toGroupDto() ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    @GetMapping
    fun getGroupsForUser(): List<GroupDto> {
        return groupService
            .findGroupsByUser(
                userId = requestedUserId,
            ).map { it.toGroupDto() }
    }

    @PostMapping
    fun createGroup(
        @Valid @RequestBody body: CreateGroupRequestDto,
    ): GroupDto {
        return groupService
            .createGroup(
                creatorId = requestedUserId,
                participantsUserIds = body.otherParticipantUserIds.toSet(),
                title = body.title,
                description = body.description,
                defaultCurrencyCode = body.defaultCurrencyCode,
            ).toGroupDto()
    }

    @PatchMapping("/{groupId}")
    fun updateGroup(
        @PathVariable("groupId") groupId: GroupId,
        @Valid @RequestBody body: UpdateGroupRequestDto,
    ): GroupDto {
        return groupService
            .updateGroup(
                groupId = groupId,
                requestedUserId = requestedUserId,
                title = body.title,
                description = body.description,
                defaultCurrencyCode = body.defaultCurrencyCode,
            ).toGroupDto()
    }

    @PostMapping("/{groupId}/add")
    fun addGroupParticipant(
        @PathVariable("groupId") groupId: GroupId,
        @Valid @RequestBody body: AddParticipantToGroupDto,
    ): GroupDto {
        return groupService
            .addParticipantsToGroup(
                requestedUserId = requestedUserId,
                groupId = groupId,
                userIds = body.userIds.toSet(),
            ).toGroupDto()
    }

    @PostMapping("/{groupId}/add-new")
    fun addNewGroupParticipant(
        @PathVariable("groupId") groupId: GroupId,
        @Valid @RequestBody body: AddNewParticipantToGroupDto,
    ): GroupDto {
        return groupService
            .addNewParticipantsToGroup(
                requestedUserId = requestedUserId,
                groupId = groupId,
                usernames = body.usernames.toSet(),
            ).toGroupDto()
    }

    @DeleteMapping("/{groupId}/leave")
    fun leaveGroup(
        @PathVariable("groupId") groupId: GroupId,
    ) {
        return groupService.removeParticipantFromGroup(
            groupId = groupId,
            userId = requestedUserId,
        )
    }

    @PostMapping("/{groupId}/invite/rotate")
    fun rotateGroupInviteToken(
        @PathVariable("groupId") groupId: GroupId,
    ): GroupDto {
        return groupService
            .rotateGroupInviteToken(
                groupId = groupId,
                requestedUserId = requestedUserId,
            ).toGroupDto()
    }

    @PostMapping("/join")
    fun joinGroup(
        @Valid @RequestBody body: JoinGroupWithInviteTokenDto,
    ): GroupDto {
        return groupService
            .joinGroupWithInviteToken(
                token = body.token,
                requestedUserId = requestedUserId,
                claimPlaceholderUserId = body.claimPlaceholderUserId,
            ).toGroupDto()
    }

    @GetMapping("/invite/preview/{token}")
    fun getGroupInvitePreview(
        @PathVariable("token") token: String,
    ): GroupInvitePreviewDto {
        return groupService.getGroupInvitePreview(token)
    }

    companion object {
        private const val DEFAULT_TAB_ENTRIES_PAGE_SIZE = 20
    }
}
