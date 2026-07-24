package de.tabmates.server.groups.service

import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.groups.domain.model.GroupParticipant
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.mappers.toGroupParticipant
import de.tabmates.server.groups.infra.database.mappers.toGroupParticipantEntity
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class GroupParticipantService(
    private val groupParticipantRepository: GroupParticipantRepository,
) {
    @Transactional
    fun createGroupParticipant(groupParticipant: GroupParticipant) {
        if (groupParticipantRepository.existsById(groupParticipant.userId)) return
        groupParticipantRepository.save(
            groupParticipant.toGroupParticipantEntity(),
        )
    }

    fun findGroupParticipantById(userId: UserId): GroupParticipant? {
        return groupParticipantRepository.findByIdOrNull(userId)?.toGroupParticipant()
    }

    @Transactional
    fun updateParticipantUsername(
        userId: UserId,
        newUsername: String,
    ) {
        val entity = groupParticipantRepository.findByIdOrNull(userId) ?: return
        entity.username = newUsername
        groupParticipantRepository.save(entity)
    }

    @Transactional
    fun updateParticipantEmail(
        userId: UserId,
        newEmail: String,
    ) {
        val entity = groupParticipantRepository.findByIdOrNull(userId) ?: return
        entity.email = newEmail
        groupParticipantRepository.save(entity)
    }

    // Account deletion, run after the user has been removed from every group. If any surviving
    // group's data still references them, keep the row but strip PII and mark it DELETED, replacing
    // the name with a non-identifying placeholder so historical entries still render ("Deleted user
    // 1a2b3c4d paid ...") without retaining the real username — an erasure request must actually
    // erase. If nothing references them any more (e.g. every group they were in got deleted too),
    // remove the row entirely so no stale data lingers. Idempotent: a redelivered event finds the
    // row already DELETED or already gone and does nothing.
    @Transactional
    fun anonymizeOrDeleteParticipant(userId: UserId) {
        val entity = groupParticipantRepository.findByIdOrNull(userId) ?: return
        if (entity.userType == UserTypeDatabase.DELETED) return
        if (groupParticipantRepository.isReferencedByAnyGroupData(userId)) {
            entity.username = "Deleted user ${userId.toString().take(DELETED_USER_ID_SUFFIX_LENGTH)}"
            entity.email = null
            entity.userType = UserTypeDatabase.DELETED
            groupParticipantRepository.save(entity)
        } else {
            groupParticipantRepository.delete(entity)
        }
    }

    @Transactional
    fun updateParticipantOnMigration(
        userId: UserId,
        email: String,
        username: String,
    ) {
        val entity = groupParticipantRepository.findByIdOrNull(userId) ?: return
        entity.email = email
        entity.username = username
        entity.userType = UserTypeDatabase.REGISTERED
        groupParticipantRepository.save(entity)
    }

    companion object {
        // Short slice of the UUID: enough to disambiguate deleted rows in a group, never the name.
        private const val DELETED_USER_ID_SUFFIX_LENGTH = 8
    }
}
