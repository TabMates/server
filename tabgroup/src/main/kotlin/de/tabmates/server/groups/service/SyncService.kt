package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.api.dto.RecurringSeriesDto
import de.tabmates.server.groups.api.dto.SyncResponseDto
import de.tabmates.server.groups.api.mappers.toGroupDto
import de.tabmates.server.groups.api.mappers.toRecurringSeriesDto
import de.tabmates.server.groups.api.mappers.toTabEntryDto
import de.tabmates.server.groups.infra.database.mappers.toGroup
import de.tabmates.server.groups.infra.database.mappers.toRecurringSeries
import de.tabmates.server.groups.infra.database.mappers.toTabEntry
import de.tabmates.server.groups.infra.database.repositories.GroupRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringExceptionRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringRuleRepository
import de.tabmates.server.groups.infra.database.repositories.RecurringSeriesRepository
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
    private val recurringSeriesRepository: RecurringSeriesRepository,
    private val recurringRuleRepository: RecurringRuleRepository,
    private val recurringExceptionRepository: RecurringExceptionRepository,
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

        val activeGroupIds = groupRepository.findAllGroupIdsByUserId(userId)

        return SyncResponseDto(
            serverTime = serverTime,
            groups = groups,
            activeGroupIds = activeGroupIds,
            tabEntries = tabEntryEntities.map { it.toTabEntry().toTabEntryDto() },
            recurringSeries = recurringSeries(activeGroupIds.toSet(), since),
        )
    }

    /**
     * Schedules for every group the user is currently in. Scoped by current membership rather than
     * by the changed-groups set above, because a schedule can change without its group changing.
     *
     * Each series is paired with its newest rule revision; superseded revisions are frozen history
     * that no client renders, so they are not shipped.
     *
     * Rules and exceptions are both fetched for the whole page in one query each. Per-series lookups
     * would put two round trips behind every schedule in the response, on the one endpoint a client
     * calls with an empty cache.
     */
    private fun recurringSeries(
        groupIds: Set<GroupId>,
        since: Instant?,
    ): List<RecurringSeriesDto> {
        if (groupIds.isEmpty()) return emptyList()

        val seriesEntities =
            if (since == null) {
                recurringSeriesRepository.findAllByGroupIdIn(groupIds)
            } else {
                recurringSeriesRepository.findAllByGroupIdInUpdatedAfter(groupIds, since)
            }
        if (seriesEntities.isEmpty()) return emptyList()

        val seriesIds = seriesEntities.mapNotNull { it.id }.toSet()

        val latestRuleBySeries =
            recurringRuleRepository
                .findAllBySeriesIdIn(seriesIds)
                .groupBy { it.seriesId }
                .mapValues { (_, rules) -> rules.maxBy { it.sequenceNo } }

        val skipsBySeries =
            recurringExceptionRepository
                .findAllBySeriesIdIn(seriesIds)
                .groupBy { it.seriesId }
                .mapValues { (_, exceptions) -> exceptions.map { it.occurrenceDate }.sorted() }

        return seriesEntities.mapNotNull { series ->
            latestRuleBySeries[series.id]?.let { rule ->
                series
                    .toRecurringSeries(
                        currentRule = rule,
                        skippedOccurrenceDates = skipsBySeries[series.id].orEmpty(),
                    ).toRecurringSeriesDto()
            }
        }
    }
}
