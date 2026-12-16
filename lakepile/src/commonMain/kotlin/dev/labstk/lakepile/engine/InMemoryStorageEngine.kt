package dev.labstk.lakepile.engine

import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.compareByCodePoint
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant

private const val BUCKETS = 256
private const val EVENTS_KEPT_FOR_A_SLOW_LISTENER = 256

/**
 * Keeps a lake in memory. Nothing survives the process.
 *
 * It is the model of what a storage engine does: small, and simple enough to be checked by
 * reading it. The engine on files is tested against it.
 *
 * The whole lake is one immutable value that a commit replaces, so a snapshot is just the value
 * it was taken from, and readers never wait for a writer.
 */
internal class InMemoryStorageEngine : StorageEngine {
    private val state = MutableStateFlow(State(sequence = 0, collections = emptyMap()))
    private val writer = Mutex()
    private val events =
        MutableSharedFlow<CommitEvent>(
            extraBufferCapacity = EVENTS_KEPT_FOR_A_SLOW_LISTENER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    override val commits: SharedFlow<CommitEvent> = events

    override suspend fun commit(
        operations: List<PileOperation>,
        at: Instant,
    ): CommitResult =
        writer.withLock {
            val current = state.value
            val changed = HashMap<String, HashMap<String, Row>>()
            val applied = ArrayList<PileOperation>()
            for (operation in operations) {
                val changedRows = changed[operation.collection]
                val stored = changedRows?.get(operation.id) ?: current.collections[operation.collection]?.get(operation.id)
                if (stored != null && stored.version >= operation.version) continue
                val rows = changedRows ?: HashMap<String, Row>().also { changed[operation.collection] = it }
                // A record the engine holds keeps the time it was first stored at; a deletion ends the record.
                val ingestedAt = if (stored != null && !stored.deleted) stored.ingestedAt else at
                rows[operation.id] = Row(operation, ingestedAt)
                applied.add(operation)
            }
            if (applied.isEmpty()) return@withLock CommitResult(current.sequence, 0)

            val collections = HashMap(current.collections)
            for ((name, rows) in changed) collections[name] = (collections[name] ?: RowTable.EMPTY).with(rows)
            val next = State(current.sequence + 1, collections)
            replace(current, next)
            events.tryEmit(CommitEvent(next.sequence, changed.keys.toSet(), applied))
            CommitResult(next.sequence, applied.size)
        }

    override suspend fun dropCollection(name: String): CommitResult =
        writer.withLock {
            val current = state.value
            if (name !in current.collections) return@withLock CommitResult(current.sequence, 0)
            val next = State(current.sequence + 1, current.collections - name)
            replace(current, next)
            events.tryEmit(CommitEvent(next.sequence, setOf(name), emptyList()))
            CommitResult(next.sequence, 0)
        }

    override fun snapshot(): StorageSnapshot = Snapshot(state.value)

    override suspend fun flush() = Unit

    /** Lets go of every record. A reader that has its snapshot goes on with it. */
    override fun close() {
        state.value = State(state.value.sequence, emptyMap(), closed = true)
    }

    /**
     * Makes [next] the lake, unless it was closed since [current] was read: a commit that was running
     * then must not bring its records back. Only one commit runs at a time, so nothing else is in between.
     */
    private fun replace(
        current: State,
        next: State,
    ) {
        if (!current.closed) state.compareAndSet(current, next)
    }

    /** How many rows of [collection] are kept sorted by arrival. For the test that deletions are not among them. */
    internal fun rowsSortedByArrival(collection: String): Int =
        state.value.collections[collection]
            ?.byArrival
            ?.size ?: 0

    private class State(
        val sequence: Long,
        val collections: Map<String, RowTable>,
        /** Whether the engine was closed. It then stays as it is. */
        val closed: Boolean = false,
    )

    private class Snapshot(
        private val state: State,
    ) : StorageSnapshot {
        override val sequence: Long get() = state.sequence

        @OptIn(InternalLakePileApi::class)
        override fun collections(): List<CollectionStatistics> =
            state.collections
                .map { (name, table) -> CollectionStatistics(name, table.liveRows) }
                .sortedWith { a, b -> compareByCodePoint(a.name, b.name) }

        override fun get(
            collection: String,
            id: String,
        ): StoredRow? = state.collections[collection]?.get(id)

        override fun scan(
            collection: String,
            spec: ScanSpec,
        ): Sequence<StoredRow> {
            val table = state.collections[collection] ?: return emptySequence()
            val ids = spec.ids
            // The table keeps its live rows in the order of arrival, once somebody has asked for it.
            val byArrival = !spec.includeDeleted && (spec.order == ScanOrder.Arrival || spec.order == ScanOrder.ArrivalReversed)
            val candidates: Sequence<Row> =
                when {
                    ids != null -> ids.asSequence().mapNotNull { table.get(it) }
                    byArrival && spec.order == ScanOrder.Arrival -> table.byArrival.asSequence()
                    byArrival -> fromTheLastArrivalBack(table.byArrival)
                    else -> table.all()
                }
            val wanted =
                candidates.filter { row ->
                    (spec.includeDeleted || !row.deleted) &&
                        (spec.createdRange == null || row.createdAt in spec.createdRange) &&
                        (spec.ingestedRange == null || row.ingestedAt in spec.ingestedRange)
                }
            if (byArrival && ids == null) return wanted
            return when (spec.order) {
                ScanOrder.None -> wanted
                ScanOrder.CreatedAscending -> wanted.sortedWith(BY_CREATION)
                ScanOrder.CreatedDescending -> wanted.sortedWith(BY_CREATION.reversed())
                ScanOrder.Arrival -> wanted.sortedWith(BY_ARRIVAL)
                ScanOrder.ArrivalReversed -> fromTheLastArrivalBack(wanted.sortedWith(BY_ARRIVAL).toList())
            }
        }

        override fun close() = Unit
    }

    private class Row(
        operation: PileOperation,
        override val ingestedAt: Instant,
    ) : StoredRow {
        override val id: String = operation.id
        override val createdAt: Instant = operation.createdAt
        override val updatedAt: Instant = operation.updatedAt
        override val version: HybridTimestamp = operation.version
        override val deleted: Boolean = operation is PileOperation.Delete
        private val data: PileValue.Object = (operation as? PileOperation.Put)?.data ?: EMPTY_OBJECT

        override fun field(name: String): PileValue? = data.fields[name]

        override fun payload(): PileValue.Object = data
    }

    /**
     * The rows of one collection by id, as a value that is never changed. A changed table shares
     * every bucket the change did not touch with the table it came from, so a write to a large
     * collection copies a small part of it.
     */
    private class RowTable(
        private val buckets: Array<Map<String, Row>?>,
        val liveRows: Long,
    ) {
        fun get(id: String): Row? = buckets[bucketOf(id)]?.get(id)

        fun all(): Sequence<Row> = buckets.asSequence().filterNotNull().flatMap { it.values }

        /**
         * Every row that is no deletion, in the order of arrival. Worked out when it is first asked
         * for, and kept. Deletions stay in the table for good, and there can be many more of them
         * than records.
         */
        val byArrival: List<Row> by lazy { all().filterNot { it.deleted }.sortedWith(BY_ARRIVAL).toList() }

        fun with(rows: Map<String, Row>): RowTable {
            val changedBuckets = buckets.copyOf()
            val copied = HashMap<Int, HashMap<String, Row>>()
            var live = liveRows
            for ((id, row) in rows) {
                val index = bucketOf(id)
                val bucket =
                    copied[index] ?: HashMap(buckets[index] ?: emptyMap()).also {
                        copied[index] = it
                        changedBuckets[index] = it
                    }
                val replaced = bucket.put(id, row)
                if (replaced != null && !replaced.deleted) live--
                if (!row.deleted) live++
            }
            return RowTable(changedBuckets, live)
        }

        private fun bucketOf(id: String): Int = (id.hashCode() and Int.MAX_VALUE) % BUCKETS

        companion object {
            val EMPTY = RowTable(arrayOfNulls(BUCKETS), liveRows = 0)
        }
    }

    private companion object {
        @OptIn(InternalLakePileApi::class)
        val BY_CREATION: Comparator<StoredRow> =
            Comparator { a, b ->
                val byTime = a.createdAt.compareTo(b.createdAt)
                if (byTime != 0) byTime else compareByCodePoint(a.id, b.id)
            }

        @OptIn(InternalLakePileApi::class)
        val BY_ARRIVAL: Comparator<StoredRow> =
            Comparator { a, b ->
                val byTime = a.ingestedAt.compareTo(b.ingestedAt)
                if (byTime != 0) byTime else compareByCodePoint(a.id, b.id)
            }

        /**
         * The rows of [inOrderOfArrival] from the last time of arrival back. Rows that arrived at
         * the same time come in the order they have, which is that of their ids.
         */
        fun <T : StoredRow> fromTheLastArrivalBack(inOrderOfArrival: List<T>): Sequence<T> =
            sequence {
                var end = inOrderOfArrival.size
                while (end > 0) {
                    var start = end - 1
                    val arrivedAt = inOrderOfArrival[start].ingestedAt
                    while (start > 0 && inOrderOfArrival[start - 1].ingestedAt == arrivedAt) start--
                    for (index in start until end) yield(inOrderOfArrival[index])
                    end = start
                }
            }
    }
}
