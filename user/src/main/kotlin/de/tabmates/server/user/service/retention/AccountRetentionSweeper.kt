package de.tabmates.server.user.service.retention

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.user.infra.config.AccountRetentionConfig
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Deletes accounts nobody has signed in to for [AccountRetentionConfig.inactivityThresholdDays],
 * warning registered users by email [AccountRetentionConfig.warningLeadTimeDays] beforehand.
 *
 * Eligibility is derived entirely from `last_signed_in_at`, which is why signing in cancels a
 * pending deletion for free — there is no scheduled state to unwind, the user simply stops matching.
 *
 * Deliberately not `@Transactional`: each account is its own transaction inside
 * [AccountRetentionProcessor], so a failure on one row cannot roll back the rows before it, and no
 * single run can hold a transaction open across hundreds of cascading deletes.
 */
@Component
class AccountRetentionSweeper(
    private val config: AccountRetentionConfig,
    private val registeredUserRepository: RegisteredUserRepository,
    private val anonymousUserRepository: AnonymousUserRepository,
    private val processor: AccountRetentionProcessor,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${tabmates.account-retention.sweep-cron:0 30 3 * * *}")
    fun sweep() {
        if (!config.enabled) return

        val now = Instant.now()
        val deleteCutoff = now.minus(config.inactivityThresholdDays, ChronoUnit.DAYS)
        val warnCutoff = now.minus(config.inactivityThresholdDays - config.warningLeadTimeDays, ChronoUnit.DAYS)

        warnDormantUsers(warnCutoff = warnCutoff, deleteCutoff = deleteCutoff)
        deleteDormantAccounts(deleteCutoff = deleteCutoff)
    }

    private fun warnDormantUsers(
        warnCutoff: Instant,
        deleteCutoff: Instant,
    ) {
        val candidates =
            registeredUserRepository.findInactivityWarningCandidates(
                warnCutoff = warnCutoff,
                deleteCutoff = deleteCutoff,
                pageable = PageRequest.of(0, config.warningBatchSize),
            )
        if (candidates.isEmpty()) return

        var warned = 0
        candidates.forEach { userId ->
            runCatching { processor.warnUser(userId, warnCutoff, config.inactivityThresholdDays) }
                .onSuccess { if (it) warned++ }
                .onFailure { logger.error("Failed to warn inactive user {}", userId, it) }
        }
        logger.info("Retention warning pass: warned {} of {} candidate(s)", warned, candidates.size)
    }

    private fun deleteDormantAccounts(deleteCutoff: Instant) {
        val pageable = PageRequest.of(0, config.deletionBatchSize)
        val candidates: List<UserId> =
            registeredUserRepository.findInactiveUserIds(deleteCutoff, pageable) +
                anonymousUserRepository.findInactiveUserIds(deleteCutoff, pageable)
        if (candidates.isEmpty()) return

        var deleted = 0
        candidates.forEach { userId ->
            runCatching { processor.deleteAccount(userId, deleteCutoff) }
                .onSuccess { if (it) deleted++ }
                .onFailure { logger.error("Failed to delete inactive account {}", userId, it) }
        }
        logger.info("Retention deletion pass: deleted {} of {} candidate(s)", deleted, candidates.size)
    }
}
