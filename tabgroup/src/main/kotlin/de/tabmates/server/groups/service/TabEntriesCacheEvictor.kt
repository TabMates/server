package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.groups.domain.event.PlaceholderClaimedEvent
import de.tabmates.server.groups.domain.event.TabEntriesChangedEvent
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Evicts the cached first-page tab-entry list for a group whenever its entries change, so a stale
 * cached list can't make clients reconciling against it drop their just-created/edited entries.
 *
 * Triggers:
 *  - [TabEntriesChangedEvent] — a tab entry was created, updated or deleted.
 *  - [PlaceholderClaimedEvent] — a placeholder was claimed, rewriting participant identity that is
 *    embedded in the cached entry DTOs (creator/paidBy/split participants).
 *
 * Eviction runs AFTER_COMMIT so a concurrent read can't repopulate the cache with pre-commit data.
 */
@Component
class TabEntriesCacheEvictor(
    private val cacheManager: CacheManager,
) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onTabEntriesChanged(event: TabEntriesChangedEvent) {
        evict(event.groupId)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onPlaceholderClaimed(event: PlaceholderClaimedEvent) {
        evict(event.groupId)
    }

    private fun evict(groupId: GroupId) {
        cacheManager.getCache("tabEntries")?.evict(groupId)
    }
}
