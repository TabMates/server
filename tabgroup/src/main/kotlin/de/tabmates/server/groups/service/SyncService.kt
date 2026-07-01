package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.dto.SyncResponseDto
import de.tabmates.server.groups.api.mappers.toGroupDto
import de.tabmates.server.groups.api.mappers.toTabEntryDto
import de.tabmates.server.groups.infra.database.mappers.toGroup
import de.tabmates.server.groups.infra.database.mappers.toTabEntry
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.TabEntryRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Serves the account-wide offline sync endpoint. A null [since] returns a full snapshot; a non-null
 * [since] returns only groups/entries changed at or after that cursor. Last-write-wins: the response
 * carries whatever is currently persisted and the client reconciles by id.
 */
@Service
class SyncService(
    private val groupRepository: GroupRepository,
    private val tabEntryRepository: TabEntryRepository,
) {
    // readOnly transaction so lazy associations (participants, splits, split participants) can be
    // initialised during DTO mapping without relying on Open-Session-In-View.
    @Transactional(readOnly = true)
    fun sync(
        userId: UserId,
        since: Instant?,
    ): SyncResponseDto {
        // Capture the cursor before querying so anything committed during/after this request is
        // caught on the next sync (queries use >= since, which is idempotent under last-write-wins).
        val serverTime = Instant.now()

        val groupEntities =
            if (since == null) {
                groupRepository.findAllByUserId(userId)
            } else {
                groupRepository.findAllByUserIdUpdatedAfter(userId, since)
            }

        // lastActivityAt is derived from each group's latest tab entry, mirroring
        // GroupService.findGroupsByUser.
        val groupIds = groupEntities.mapNotNull { it.id }.toSet()
        val latestTabEntries =
            if (groupIds.isEmpty()) {
                emptyMap()
            } else {
                tabEntryRepository
                    .findLatestTabEntryByGroupIds(groupIds)
                    .associateBy { it.groupId }
            }

        val groups =
            groupEntities.map { entity ->
                entity
                    .toGroup(lastTabEntry = latestTabEntries[entity.id]?.toTabEntry())
                    .toGroupDto()
            }

        val tabEntryEntities =
            if (since == null) {
                tabEntryRepository.findAllByUserGroups(userId)
            } else {
                tabEntryRepository.findByUserGroupsModifiedAfter(userId, since)
            }

        return SyncResponseDto(
            serverTime = serverTime,
            groups = groups,
            activeGroupIds = groupRepository.findAllGroupIdsByUserId(userId),
            tabEntries = tabEntryEntities.map { it.toTabEntry().toTabEntryDto() },
        )
    }
}
