package de.tabmates.server.groups.service

import de.tabmates.server.groups.domain.event.PlaceholderClaimedEvent
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

@Component
class PlaceholderClaimedCacheEvictor(
    private val cacheManager: CacheManager,
) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onPlaceholderClaimed(event: PlaceholderClaimedEvent) {
        cacheManager.getCache("tabEntries")?.evict(event.groupId)
    }
}
