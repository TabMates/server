package de.tabmates.server.groups.infra.messaging

import de.tabmates.server.common.domain.events.user.UserEvent
import de.tabmates.server.common.infra.messagequeue.MessageQueues
import de.tabmates.server.groups.domain.model.GroupParticipant
import de.tabmates.server.groups.domain.model.UserType
import de.tabmates.server.groups.service.GroupParticipantService
import de.tabmates.server.groups.service.GroupService
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component

@Component
class TabGroupUserEventListener(
    private val groupParticipantService: GroupParticipantService,
    private val groupService: GroupService,
) {
    @RabbitListener(queues = [MessageQueues.TABGROUP_USER_EVENTS])
    fun handleUserEvent(event: UserEvent) {
        when (event) {
            is UserEvent.Verified -> {
                groupParticipantService.createGroupParticipant(
                    groupParticipant =
                        GroupParticipant(
                            userId = event.userId,
                            username = event.username,
                            email = event.email,
                            userType = UserType.REGISTERED,
                        ),
                )
            }

            is UserEvent.AnonymousUserCreated -> {
                groupParticipantService.createGroupParticipant(
                    groupParticipant =
                        GroupParticipant(
                            userId = event.userId,
                            username = event.username,
                            email = null,
                            userType = UserType.ANONYMOUS,
                        ),
                )
            }

            is UserEvent.UsernameUpdated -> {
                groupParticipantService.updateParticipantUsername(
                    userId = event.userId,
                    newUsername = event.newUsername,
                )
            }

            is UserEvent.AnonymousToRegisteredMigrated -> {
                groupParticipantService.updateParticipantOnMigration(
                    userId = event.userId,
                    email = event.email,
                    username = event.username,
                )
            }

            is UserEvent.EmailUpdated -> {
                groupParticipantService.updateParticipantEmail(
                    userId = event.userId,
                    newEmail = event.newEmail,
                )
            }

            is UserEvent.Deleted -> {
                groupService.removeUserFromAllGroups(event.userId)
                groupParticipantService.anonymizeOrDeleteParticipant(
                    userId = event.userId,
                    username = event.username,
                )
            }

            else -> {
                Unit
            }
        }
    }
}
