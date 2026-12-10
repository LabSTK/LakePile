package dev.labstk.lakepile.engine

import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileValue
import kotlinx.coroutines.flow.SharedFlow
import kotlin.time.Instant

/**
 * How a lake keeps its records. The lake above it knows nothing else about storage: an engine in
 * memory and an engine on files are used through this interface alone, and both pass the same
 * contract suite.
 */
internal interface StorageEngine : AutoCloseable {
    /**
     * Applies [operations] as one: all of them become visible together. For each record the
     * larger version wins, and an operation that is not larger than what is stored is dropped,
     * so committing the same operations again, or in another order, ends in the same state.
     *
     * [at] is the time of this commit on this copy of the lake. A record that the commit brings
     * and that the engine does not hold, or holds only as a deletion, is first stored at that
     * time; a record the engine holds keeps the time it was first stored at.
     *
     * This is the only way records change.
     */
    suspend fun commit(
        operations: List<PileOperation>,
        at: Instant,
    ): CommitResult

    /**
     * Forgets the collection [name] and everything in it, deletions included. It is not an
     * operation with a version: it happens here and now, on this copy of the lake only.
     */
    suspend fun dropCollection(name: String): CommitResult

    /** A view of the lake as it is now. It does not change while later commits happen. Close it after use. */
    fun snapshot(): StorageSnapshot

    /** One event for every commit that changed something, in order. */
    val commits: SharedFlow<CommitEvent>

    /** Makes everything committed so far durable. */
    suspend fun flush()
}

/** What a commit did. */
internal data class CommitResult(
    /** The sequence number of the lake after the commit. It grows by one with every commit that changes something. */
    val sequence: Long,
    /** How many of the operations changed something. */
    val applied: Int,
)

/** A commit that changed something. */
internal data class CommitEvent(
    val sequence: Long,
    /** The collections it touched. */
    val collections: Set<String>,
    /** The operations that changed something. Empty when a collection was dropped. */
    val operations: List<PileOperation>,
)

/** A view of the lake at one sequence number. */
internal interface StorageSnapshot : AutoCloseable {
    val sequence: Long

    /** Every collection the lake knows, including one that holds only deletions. */
    fun collections(): List<CollectionStatistics>

    /** The latest version of the record, which may be a deletion, or `null` when the lake has none. */
    fun get(
        collection: String,
        id: String,
    ): StoredRow?

    /**
     * The rows of [collection] that [spec] asks for. The ranges in [spec] are hints that let the
     * engine skip work: it may still return a row outside a range, and the caller checks again.
     * It never leaves out a row that lies inside all of them.
     */
    fun scan(
        collection: String,
        spec: ScanSpec,
    ): Sequence<StoredRow>
}

internal data class CollectionStatistics(
    val name: String,
    /** Records that are not deleted. */
    val liveRecords: Long,
)

/** What a scan should return. */
internal data class ScanSpec(
    /** Only rows created in this range, when given. */
    val createdRange: TimeRange? = null,
    /** Only rows with these ids, when given. */
    val ids: Set<String>? = null,
    val order: ScanOrder = ScanOrder.None,
    /** Also return deletions. */
    val includeDeleted: Boolean = false,
    /** Only rows that were first stored in this range, when given. */
    val ingestedRange: TimeRange? = null,
    /** Only rows whose fields lie in these ranges. An engine that keeps no statistics on fields ignores them. */
    val fieldRanges: List<FieldRange> = emptyList(),
)

/**
 * What a query asks of one field at the top of the content of a record: a value from [lower]
 * up to [upper], in the order of the data model. A bound that is `null` is open.
 */
internal data class FieldRange(
    val field: String,
    val lower: PileValue?,
    val lowerIncluded: Boolean,
    val upper: PileValue?,
    val upperIncluded: Boolean,
)

/** A range of time: from [start] on, and before [end]. A bound that is `null` is open. */
internal data class TimeRange(
    val start: Instant?,
    val end: Instant?,
) {
    operator fun contains(time: Instant): Boolean = (start == null || time >= start) && (end == null || time < end)
}

internal enum class ScanOrder {
    /** Whatever order is cheapest. */
    None,

    /** By the time of creation, oldest first; rows created at the same time by id. */
    CreatedAscending,

    /** By the time of creation, newest first; rows created at the same time by id, reversed. */
    CreatedDescending,

    /**
     * In the order of arrival, which is the order of the rows of a query that does not sort: by
     * the time this engine first stored the record, earliest first; records first stored at the
     * same time by id.
     */
    Arrival,

    /**
     * From the last arrival back: by the time this engine first stored the record, latest first.
     * Records first stored at the same time stay in the order of their ids, as a stable sort of
     * [Arrival] would leave them.
     */
    ArrivalReversed,
}

/** One version of a record, as an engine holds it. */
internal interface StoredRow {
    val id: String
    val createdAt: Instant

    /** When this engine first stored the record. Of a deletion: that of the record it deleted. */
    val ingestedAt: Instant
    val updatedAt: Instant
    val version: HybridTimestamp
    val deleted: Boolean

    /** One field of the content, without building the rest of it. `null` when the record has no such field. */
    fun field(name: String): PileValue?

    /** The whole content. Empty for a deletion. */
    fun payload(): PileValue.Object
}
