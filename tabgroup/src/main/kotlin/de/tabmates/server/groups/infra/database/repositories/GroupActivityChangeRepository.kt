package de.tabmates.server.groups.infra.database.repositories

import de.tabmates.server.common.domain.type.GroupActivityChangeId
import de.tabmates.server.common.domain.type.GroupActivityId
import de.tabmates.server.groups.infra.database.entities.GroupActivityChangeEntity
import org.springframework.data.jpa.repository.JpaRepository

interface GroupActivityChangeRepository : JpaRepository<GroupActivityChangeEntity, GroupActivityChangeId> {
    /**
     * Loads the changes for a whole feed page in one query.
     *
     * Deliberately not a `LEFT JOIN FETCH` on the feed query itself: a fetch join combined with
     * pagination makes Hibernate silently page in memory, which would pull the entire log for every
     * request.
     */
    fun findByActivityIdIn(activityIds: Collection<GroupActivityId>): List<GroupActivityChangeEntity>
}
