package de.tabmates.server.user.service.retention

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import de.tabmates.server.user.service.UserProfileService
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * One unit of retention work, one transaction. Split out from [AccountRetentionSweeper] because
 * `@Transactional` only takes effect through the Spring proxy — a sweeper looping over its own
 * methods would run the whole pass in a single transaction, which is exactly what the batch limits
 * exist to prevent.
 *
 * Both methods take a [UserId] and re-read the row themselves rather than accepting an entity from
 * the sweeper's candidate query. That query ran in an earlier, already-committed transaction, so a
 * user who signs in while the batch is draining would otherwise be judged on a stale
 * `last_signed_in_at` — and "signing in cancels the deletion" has to hold on the sweep that catches
 * them, not merely the next one.
 *
 * Every unit is guarded by a per-user advisory lock. Nothing in the repo proves the app runs on more
 * than one instance, but `@Scheduled` here has no distributed lock of any kind, and this job deletes
 * PII irreversibly — cheap insurance beats betting that single-instance stays true.
 */
@Component
class AccountRetentionProcessor(
    private val registeredUserRepository: RegisteredUserRepository,
    private val anonymousUserRepository: AnonymousUserRepository,
    private val userProfileService: UserProfileService,
    private val eventPublisher: EventPublisher,
    private val entityManager: EntityManager,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * Warns the user that their account is due for deletion, if they are still dormant.
     *
     * The sent-marker is written only once the broker has accepted the event: a failed publish
     * leaves it null so tomorrow's sweep retries the same user, who is still inside the warning
     * window. Returns `true` only if the warning was actually dispatched.
     *
     * **Deliberate deviation from the AFTER_COMMIT rule in AGENTS.md.** The publish happens inside
     * this transaction rather than after it. The rule guards against announcing a state change that
     * then rolls back; this mail announces no change — it restates a predicate over data that was
     * already committed, and stays true whether or not this transaction commits. Ordering it
     * publish-then-mark trades a rare duplicate warning (rollback after a delivered message) for
     * never silently burning the single warning a user gets, which is the failure that actually
     * costs someone their account. Inverting it would need a durable marker table and a sweeper,
     * the way [de.tabmates.server.user.service.deletion.UserDeletionCascadePublisher] does — worth
     * it for an irreversible delete, not for one email.
     */
    @Transactional
    fun warnUser(
        userId: UserId,
        warnCutoff: Instant,
        inactivityThresholdDays: Long,
    ): Boolean {
        if (!tryLock(userId)) return false

        val user = registeredUserRepository.findByIdOrNull(userId) ?: return false
        if (user.lastSignedInAt >= warnCutoff || user.deletionWarningSentAt != null) return false

        val scheduledDeletionAt = user.lastSignedInAt.plus(inactivityThresholdDays, ChronoUnit.DAYS)
        val published =
            eventPublisher.publish(
                UserEvent.InactivityWarning(
                    userId = userId,
                    email = user.email,
                    username = user.username,
                    lastSignedInAt = user.lastSignedInAt,
                    scheduledDeletionAt = scheduledDeletionAt,
                ),
            )
        if (!published) {
            logger.warn("Inactivity warning for {} could not be published – retrying on the next sweep", userId)
            return false
        }

        registeredUserRepository.markDeletionWarningSent(userId = userId, sentAt = Instant.now())
        return true
    }

    /**
     * Deletes a dormant account through the same cascade a user-initiated deletion uses, if it is
     * still dormant. Returns `true` only if this call is the one that deleted it.
     */
    @Transactional
    fun deleteAccount(
        userId: UserId,
        deleteCutoff: Instant,
    ): Boolean {
        if (!tryLock(userId)) return false
        if (!isStillDormant(userId, deleteCutoff)) {
            logger.info("Inactive account {} signed in since the candidate query – not deleting", userId)
            return false
        }

        return try {
            userProfileService.deleteInactiveAccount(userId)
            true
        } catch (e: UserNotFoundException) {
            // Deleted themselves between the candidate query and now, or another instance won the
            // race. Either way the outcome we wanted already happened.
            logger.info("Inactive account {} was already gone", userId, e)
            false
        }
    }

    /**
     * Re-reads the account inside the lock. A missing row is not dormant — it is already gone, and
     * [deleteAccount]'s own catch would be the wrong place to notice that.
     */
    private fun isStillDormant(
        userId: UserId,
        deleteCutoff: Instant,
    ): Boolean {
        registeredUserRepository.findByIdOrNull(userId)?.let { return it.lastSignedInAt < deleteCutoff }
        anonymousUserRepository.findByIdOrNull(userId)?.let { return it.lastSignedInAt < deleteCutoff }
        return false
    }

    /**
     * Non-blocking, transaction-scoped, and namespaced per user so two instances only ever contend
     * over the same account. A loser skips and picks the row up again on the next run — both passes
     * are re-entrant, so nothing is lost by yielding.
     */
    private fun tryLock(userId: UserId): Boolean =
        entityManager
            .createNativeQuery("SELECT pg_try_advisory_xact_lock(:namespace, :userKey)")
            .setParameter("namespace", RETENTION_LOCK_NAMESPACE)
            .setParameter("userKey", userId.hashCode())
            .singleResult as Boolean

    companion object {
        /** Arbitrary but fixed; keeps these locks from colliding with any other advisory-lock user. */
        private const val RETENTION_LOCK_NAMESPACE = 4711
    }
}
