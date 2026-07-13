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
}
