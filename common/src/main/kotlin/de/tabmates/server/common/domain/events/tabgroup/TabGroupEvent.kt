package de.tabmates.server.common.domain.events.tabgroup

import de.tabmates.server.common.domain.events.TabMatesEvent
import de.tabmates.server.common.domain.type.GroupId
import de.tabmates.server.common.domain.type.TabEntryId
import de.tabmates.server.common.domain.type.UserId
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

sealed class TabGroupEvent(
    override val eventId: String = UUID.randomUUID().toString(),
    override val exchange: String = TabGroupEventConstants.TABGROUP_EXCHANGE,
    override val occurredAt: Instant = Instant.now(),
) : TabMatesEvent {
    enum class EntryKind { EXPENSE, INCOME, SETTLEMENT }

    abstract val groupId: GroupId
    abstract val groupName: String
    abstract val actorId: UserId
    abstract val actorUsername: String

    /**
     * Users who should be informed about this event. May still contain the actor;
     * consumers are responsible for excluding the actor's own devices/sessions.
     */
    abstract val recipientUserIds: Set<UserId>

    data class EntryAdded(
        val tabEntryId: TabEntryId,
        override val groupId: GroupId,
        override val groupName: String,
        val entryKind: EntryKind,
        val entryTitle: String,
        val amount: BigDecimal,
        val currencyCode: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val payerUsername: String? = null,
        val payeeUsername: String? = null,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_ENTRY_ADDED,
    ) : TabGroupEvent()

    data class EntryUpdated(
        val tabEntryId: TabEntryId,
        override val groupId: GroupId,
        override val groupName: String,
        val entryKind: EntryKind,
        val entryTitle: String,
        val amount: BigDecimal,
        val currencyCode: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val payerUsername: String? = null,
        val payeeUsername: String? = null,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_ENTRY_UPDATED,
    ) : TabGroupEvent()

    data class EntryDeleted(
        val tabEntryId: TabEntryId,
        override val groupId: GroupId,
        override val groupName: String,
        val entryKind: EntryKind,
        val entryTitle: String,
        val amount: BigDecimal,
        val currencyCode: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val payerUsername: String? = null,
        val payeeUsername: String? = null,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_ENTRY_DELETED,
    ) : TabGroupEvent()

    data class ParticipantsJoined(
        override val groupId: GroupId,
        override val groupName: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val joinedUserIds: Set<UserId>,
        val joinedUsernames: List<String>,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_PARTICIPANTS_JOINED,
    ) : TabGroupEvent()

    /**
     * Someone was removed from a group, told to the members who remain. Its counterpart
     * [RemovedFromGroup] carries the same removal to the removed user alone.
     *
     * The two exist separately because content is rendered once per locale for a whole recipient
     * set, not per recipient — one event therefore cannot say "Ann removed you" to the target and
     * "Ann removed Bo" to everyone else. Splitting the audiences is what makes both texts possible.
     */
    data class ParticipantRemoved(
        override val groupId: GroupId,
        override val groupName: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val removedUserId: UserId,
        val removedUsername: String,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_PARTICIPANT_REMOVED,
    ) : TabGroupEvent()

    /**
     * The removed user's half of a removal — see [ParticipantRemoved]. [recipientUserIds] holds
     * exactly [removedUserId], who by then is no longer a member of the group.
     */
    data class RemovedFromGroup(
        override val groupId: GroupId,
        override val groupName: String,
        override val actorId: UserId,
        override val actorUsername: String,
        val removedUserId: UserId,
        override val recipientUserIds: Set<UserId>,
        override val eventKey: String = TabGroupEventConstants.TABGROUP_REMOVED_FROM_GROUP,
    ) : TabGroupEvent()
}
