package de.tabmates.server.groups.service

import de.tabmates.server.groups.infra.database.entities.GroupParticipantEntity
import de.tabmates.server.groups.infra.database.entities.UserTypeDatabase
import de.tabmates.server.groups.infra.database.repositories.GroupActivityRepository
import de.tabmates.server.groups.infra.database.repositories.GroupParticipantRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Account deletion versus the activity log. The feed denormalizes the member's name so a row still
 * renders after they are gone, which makes it the one store an erasure could quietly miss — and the
 * only append-only one, so a later pass could not repair it.
 */
class GroupParticipantErasureTest {
    private val groupParticipantRepository = mockk<GroupParticipantRepository>(relaxed = true)
    private val groupActivityRepository = mockk<GroupActivityRepository>(relaxed = true)

    private val service =
        GroupParticipantService(
            groupParticipantRepository = groupParticipantRepository,
            groupActivityRepository = groupActivityRepository,
        )

    init {
        // mockk relaxes the erased JpaRepository.save to Object; the Kotlin call site expects the
        // entity type, so it needs a real answer even though the return value is unused.
        every { groupParticipantRepository.save(any()) } answers { firstArg() }
    }

    private val userId = UUID.fromString("1a2b3c4d-0000-0000-0000-000000000000")

    private fun participant(type: UserTypeDatabase = UserTypeDatabase.REGISTERED) =
        GroupParticipantEntity(
            userId = userId,
            username = "Real Name",
            email = "real@x.test",
            userType = type,
        )

    @Test
    fun `an anonymized participant has their name scrubbed from the activity feed too`() {
        val entity = participant()
        every { groupParticipantRepository.findById(userId) } returns Optional.of(entity)
        every { groupParticipantRepository.isReferencedByAnyGroupData(userId) } returns true

        service.anonymizeOrDeleteParticipant(userId)

        val name = slot<String>()
        verify(exactly = 1) { groupActivityRepository.anonymizeTargetUsername(userId, capture(name)) }
        // The same placeholder the participant row gets, so the two can never disagree.
        assertEquals(entity.username, name.captured)
        assertFalse(name.captured.contains("Real Name"))
        assertEquals("Deleted user 1a2b3c4d", name.captured)
    }

    @Test
    fun `a participant deleted outright is still scrubbed from the activity feed`() {
        // The delete branch removes the participant row entirely, and the feed holds no foreign key
        // that would have stopped it — so the scrub has to happen before the branch, not inside it.
        val entity = participant()
        every { groupParticipantRepository.findById(userId) } returns Optional.of(entity)
        every { groupParticipantRepository.isReferencedByAnyGroupData(userId) } returns false

        service.anonymizeOrDeleteParticipant(userId)

        verify(exactly = 1) { groupActivityRepository.anonymizeTargetUsername(userId, "Deleted user 1a2b3c4d") }
        verify(exactly = 1) { groupParticipantRepository.delete(entity) }
    }

    @Test
    fun `an already erased participant is left alone`() {
        // Idempotent on RabbitMQ redelivery: a second UserEvent.Deleted must not re-run anything.
        every { groupParticipantRepository.findById(userId) } returns
            Optional.of(participant(UserTypeDatabase.DELETED))

        service.anonymizeOrDeleteParticipant(userId)

        verify(exactly = 0) { groupActivityRepository.anonymizeTargetUsername(any(), any()) }
    }

    @Test
    fun `a username change does not rewrite past activity`() {
        // Activity snapshots are the name as it was at event time; only erasure overrides that.
        every { groupParticipantRepository.findById(userId) } returns Optional.of(participant())

        service.updateParticipantUsername(userId, "New Name")

        verify(exactly = 0) { groupActivityRepository.anonymizeTargetUsername(any(), any()) }
    }
}
