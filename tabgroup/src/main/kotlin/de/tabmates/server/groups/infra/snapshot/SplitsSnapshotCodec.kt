package de.tabmates.server.groups.infra.snapshot

import de.tabmates.server.groups.infra.database.entities.TabEntrySplitEntity
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal

data class SplitSnapshotData(
    val participantId: String,
    val splitType: String,
    val value: BigDecimal,
    val resolvedAmount: BigDecimal,
)

object SplitsSnapshotCodec {
    private val objectMapper: JsonMapper =
        JsonMapper
            .builder()
            .addModule(kotlinModule())
            .build()

    private val listType =
        objectMapper.typeFactory.constructCollectionType(List::class.java, SplitSnapshotData::class.java)

    fun parse(json: String): List<SplitSnapshotData> {
        if (json.isBlank() || json == "[]") return emptyList()
        return objectMapper.readValue(json, listType)
    }

    fun write(snapshots: List<SplitSnapshotData>): String = objectMapper.writeValueAsString(snapshots)

    fun fromEntities(splits: List<TabEntrySplitEntity>): List<SplitSnapshotData> =
        splits.map { split ->
            SplitSnapshotData(
                participantId = split.participantId.toString(),
                splitType = split.splitType.name,
                value = split.value,
                resolvedAmount = split.resolvedAmount,
            )
        }
}

fun List<TabEntrySplitEntity>.toSplitsSnapshotJson(): String =
    SplitsSnapshotCodec.write(SplitsSnapshotCodec.fromEntities(this))
