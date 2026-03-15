package de.tabmates.server.user.service

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.domain.type.UserId
import de.tabmates.server.common.infra.messagequeue.EventPublisher
import de.tabmates.server.user.domain.exception.UserNotFoundException
import de.tabmates.server.user.domain.model.User
import de.tabmates.server.user.infra.database.mappers.toUser
import de.tabmates.server.user.infra.database.repositories.AnonymousUserRepository
import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserProfileService(
    private val registeredUserRepository: RegisteredUserRepository,
    private val anonymousUserRepository: AnonymousUserRepository,
    private val eventPublisher: EventPublisher,
) {
    @Transactional
    fun changeUsername(
        userId: UserId,
        newUsername: String,
    ): User {
        val trimmedUsername = newUsername.trim()

        registeredUserRepository.findByIdOrNull(userId)?.let { registeredUser ->
            val oldUsername = registeredUser.username
            registeredUser.username = trimmedUsername
            val savedUser = registeredUserRepository.save(registeredUser).toUser()
            eventPublisher.publish(
                event =
                    UserEvent.UsernameUpdated(
                        userId = userId,
                        oldUsername = oldUsername,
                        newUsername = trimmedUsername,
                    ),
            )
            return savedUser
        }

        val anonymousUser = anonymousUserRepository.findByIdOrNull(userId) ?: throw UserNotFoundException()
        val oldUsername = anonymousUser.username
        anonymousUser.username = trimmedUsername
        val savedUser = anonymousUserRepository.save(anonymousUser).toUser()
        eventPublisher.publish(
            event =
                UserEvent.UsernameUpdated(
                    userId = userId,
                    oldUsername = oldUsername,
                    newUsername = trimmedUsername,
                ),
        )
        return savedUser
    }
}
