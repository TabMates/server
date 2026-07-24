package de.tabmates.server.user.service.deletion

import de.tabmates.server.user.infra.database.repositories.PendingUserDeletionRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Safety net for the account-deletion cascade. Any marker that outlives [GRACE_PERIOD] without being
 * confirmed (broker was down when the user was deleted, or the confirm timed out) is re-published.
 * The grace period keeps the sweep from racing the AFTER_COMMIT fast path for freshly deleted users.
 * Runs on every instance; re-publishing is safe because the downstream consumers are idempotent.
 */
@Component
class PendingUserDeletionSweeper(
    private val pendingUserDeletionRepository: PendingUserDeletionRepository,
    private val cascadePublisher: UserDeletionCascadePublisher,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${tabmates.user-deletion-sweep.interval-ms:60000}")
    fun sweep() {
        val stale = pendingUserDeletionRepository.findByCreatedAtLessThan(Instant.now().minus(GRACE_PERIOD))
        if (stale.isEmpty()) return

        logger.warn("Re-publishing {} unconfirmed account-deletion cascade event(s)", stale.size)
        stale.forEach { cascadePublisher.publishAndClear(it.userId, it.username) }
    }

    companion object {
        private val GRACE_PERIOD: Duration = Duration.ofMinutes(2)
    }
}
