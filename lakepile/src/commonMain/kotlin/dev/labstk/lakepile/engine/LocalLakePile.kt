package dev.labstk.lakepile.engine

import dev.labstk.lakepile.BatchCollection
import dev.labstk.lakepile.BatchScope
import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.CollectionSchema
import dev.labstk.lakepile.CommitInfo
import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.ExperimentalLakePileApi
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.HybridLogicalClock
import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.IdGenerator
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakeInfo
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileAdmin
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.OwnDispatcher
import dev.labstk.lakepile.PileCollection
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValidator
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryExplanation
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryResult
import dev.labstk.lakepile.QueryToRun
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.RunChecks
import dev.labstk.lakepile.checkConditionToRun
import dev.labstk.lakepile.checkQueryToRun
import dev.labstk.lakepile.damql.readConditionToRun
import dev.labstk.lakepile.damql.readQueryToRun
import dev.labstk.lakepile.failureOf
import dev.labstk.lakepile.printable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * A lake on this device, on top of a [StorageEngine].
 *
 * It is the one writer of the lake. Every write is turned into operations here, under one lock:
 * the record's current version is read, the new version gets its stamp from the hybrid logical
 * clock, and the operations of one call are committed together. Reads take no lock; they look
 * at a snapshot.
 *
 * A write reads the clock of the device once. That reading is the `createdAt` of a new record
 * whose write gives none, and it is what the version stamps of the write are made from. The
 * time of the first stamp is when the write's new records were first stored (`ingestedAt`).
 *
 * All work runs on [dispatcher], whatever thread the caller is on.
 */
@OptIn(InternalLakePileApi::class, ExperimentalLakePileApi::class)
internal class LocalLakePile(
    private val engine: StorageEngine,
    clock: Clock,
    private val idGenerator: IdGenerator,
    replicaId: ReplicaId,
    private val limits: PileLimits,
    private val dispatcher: CoroutineDispatcher,
    private val queryLimits: QueryLimits,
    private val timeSource: TimeSource,
    private val lakeId: String,
) : LakePile,
    LakePileAdmin,
    SystemAccess {
    private val validator = PileValidator(limits)

    /**
     * Whether the lake does what answers a query sooner (docs/spec/damql.md §8.5). Only a test
     * turns it off, to see that the rows are the same without.
     */
    internal var rewrites: Boolean = true
    private val hybridClock = HybridLogicalClock(clock, replicaId)
    private val writer = Mutex()

    @Volatile
    private var closed = false

    override fun collection(name: String): PileCollection {
        ensureOpen()
        validator.collectionName(name)
        return Collection(name)
    }

    override fun systemCollection(name: String): PileCollection {
        ensureOpen()
        validator.systemCollectionName(name)
        return Collection(name)
    }

    override suspend fun collections(): List<CollectionInfo> =
        read { snapshot ->
            snapshot
                .collections()
                .filterNot { it.name.startsWith(SYSTEM_PREFIX) }
                .map { CollectionInfo(it.name, it.liveRecords) }
        }

    override suspend fun dropCollection(name: String) {
        ensureOpen()
        validator.collectionName(name)
        withContext(dispatcher) {
            writer.withLock {
                ensureOpen()
                engine.dropCollection(name)
            }
        }
    }

    override suspend fun batch(block: BatchScope.() -> Unit): CommitInfo =
        write {
            val batch = Batch()
            try {
                batch.block()
            } finally {
                batch.end()
            }
            batch.changes
        }.commit

    override suspend fun query(
        damql: String,
        params: QueryParams,
        timeZone: String?,
    ): QueryResult =
        running(null, params, {
            readQueryToRun(damql, params, queryLimits, recordsOnly = false, checksOfALake(null, timeZone))
        }) { it.result() }

    override suspend fun query(
        query: Query,
        params: QueryParams,
    ): QueryResult =
        running(null, params, { checkQueryToRun(query, params, queryLimits, recordsOnly = false, checksOfALake(null)) }) { it.result() }

    override suspend fun explain(
        damql: String,
        params: QueryParams,
        timeZone: String?,
    ): QueryExplanation =
        running(null, params, {
            readQueryToRun(damql, params, queryLimits, recordsOnly = false, checksOfALake(null, timeZone))
        }) { it.explanation() }

    override suspend fun explain(
        query: Query,
        params: QueryParams,
    ): QueryExplanation =
        running(
            null,
            params,
            { checkQueryToRun(query, params, queryLimits, recordsOnly = false, checksOfALake(null)) },
        ) { it.explanation() }

    /**
     * Checks a query and runs it on the lake as it is now. A text is read here, once, on the
     * lake's own dispatcher; what runs the query only ever sees the model. [collection] is the
     * collection the query was handed to, or `null` when the query names its own.
     */
    private suspend fun <T> running(
        collection: String?,
        params: QueryParams,
        check: () -> QueryToRun,
        use: (QueryRun) -> T,
    ): T {
        ensureOpen()
        return withContext(dispatcher) {
            ensureOpen()
            val checked = check()
            val query = checked.query
            if (query == null || checked.diagnostics.any { it.severity == Diagnostic.Severity.Error }) throw failureOf(checked.diagnostics)
            // The checks refuse a query that has no source and was handed to no collection.
            val source = collection ?: checkNotNull(query.from)
            val now = Instant.fromEpochMilliseconds(hybridClock.wallMilliseconds())
            val job = coroutineContext[Job]
            engine.snapshot().use { snapshot ->
                use(QueryRun(snapshot, checked, source, params, now, queryLimits, timeSource, job, rewrites))
            }
        }
    }

    override suspend fun info(): LakeInfo {
        ensureOpen()
        return LakeInfo(lakeId, limits, queryLimits)
    }

    override suspend fun apply(
        operations: List<PileOperation>,
        acceptVersionsFromTheFuture: Boolean,
    ): CommitInfo {
        ensureOpen()
        return withContext(dispatcher) {
            // What is stored is what was checked: the list belongs to the caller, who can change it while this call waits.
            validator.batchSize(operations.size)
            val own = operations.toList()
            validator.batchSize(own.size)
            for (operation in own) validator.operation(operation)
            writer.withLock {
                ensureOpen()
                if (own.isEmpty()) return@withLock CommitInfo(engine.snapshot().use { it.sequence }, 0)
                val wallMilliseconds = hybridClock.wallMilliseconds()
                if (!acceptVersionsFromTheFuture) refuseTimesFromTheFuture(own, wallMilliseconds)
                val newest = own.maxOf { it.version }
                hybridClock.observe(newest)
                // When the records arrive here: this lake's own clock, which is now past every version it applied.
                val arrivedAt = maxOf(wallMilliseconds, hybridClock.last?.milliseconds ?: newest.milliseconds)
                val result = engine.commit(own.map(::inWholeMilliseconds), Instant.fromEpochMilliseconds(arrivedAt))
                CommitInfo(result.sequence, result.applied)
            }
        }
    }

    private fun refuseTimesFromTheFuture(
        operations: List<PileOperation>,
        wallMilliseconds: Long,
    ) {
        val latestAccepted = wallMilliseconds + limits.aheadOfClock.inWholeMilliseconds
        val tooFar = operations.firstOrNull { it.version.milliseconds > latestAccepted }
        if (tooFar != null) {
            throw LakePileException.InvalidArgument(
                "The version of record '${printable(tooFar.id)}' in collection '${tooFar.collection}' is more than " +
                    "${limits.aheadOfClock} ahead of this lake's clock.",
                "Check the clock of the machine the change comes from. To restore data that a wrong clock stamped, " +
                    "pass acceptVersionsFromTheFuture = true.",
            )
        }
        for (operation in operations) {
            validator.createdAt(operation.collection, operation.id, operation.createdAt, wallMilliseconds, fromAnotherCopy = true)
        }
    }

    private fun inWholeMilliseconds(operation: PileOperation): PileOperation {
        val createdAt = Instant.fromEpochMilliseconds(operation.createdAt.toEpochMilliseconds())
        val updatedAt = Instant.fromEpochMilliseconds(operation.updatedAt.toEpochMilliseconds())
        return when (operation) {
            is PileOperation.Put -> operation.copy(createdAt = createdAt, updatedAt = updatedAt)
            is PileOperation.Delete -> operation.copy(createdAt = createdAt, updatedAt = updatedAt)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        engine.close()
    }

    private fun recordOf(row: StoredRow): PileRecord =
        PileRecord(row.id, row.payload(), row.createdAt, row.ingestedAt, row.updatedAt, row.version)

    private fun ensureOpen() {
        if (closed) {
            throw LakePileException.Closed("This lake is closed.", "Open the lake again to go on using it.")
        }
    }

    private suspend fun <T> read(block: (StorageSnapshot) -> T): T {
        ensureOpen()
        return withContext(dispatcher) {
            ensureOpen()
            engine.snapshot().use(block)
        }
    }

    /**
     * The one path of every write. [changes] is called under the writer's lock and says what to
     * do; each change is checked, turned into an operation against the record as the changes
     * before it left it, and all operations are committed as one. A change that fails makes the
     * call fail before anything is committed.
     */
    private suspend fun write(changes: () -> List<Change>): Written {
        ensureOpen()
        return withContext(dispatcher) {
            writer.withLock {
                ensureOpen()
                val wanted = changes()
                validator.batchSize(wanted.size)
                engine.snapshot().use { snapshot ->
                    val resolution = Resolution(snapshot, hybridClock.wallMilliseconds())
                    for (change in wanted) resolution.resolve(change)
                    val sequence =
                        if (resolution.operations.isEmpty()) {
                            snapshot.sequence
                        } else {
                            engine.commit(resolution.operations, resolution.storedAt()).sequence
                        }
                    Written(CommitInfo(sequence, resolution.operations.size), resolution.results)
                }
            }
        }
    }

    private class Written(
        val commit: CommitInfo,
        /** For each change, in order: the record it left, or for a deletion the record it removed; `null` when there was none. */
        val results: List<PileRecord?>,
    )

    private sealed interface Change {
        val collection: String
        val id: String

        class Add(
            override val collection: String,
            override val id: String,
            val data: PileValue.Object,
            val createdAt: Instant?,
        ) : Change

        class Insert(
            override val collection: String,
            override val id: String,
            val data: PileValue.Object,
            val createdAt: Instant?,
        ) : Change

        class Put(
            override val collection: String,
            override val id: String,
            val data: PileValue.Object,
            val createdAt: Instant?,
        ) : Change

        class Patch(
            override val collection: String,
            override val id: String,
            val mergePatch: PileValue.Object,
        ) : Change

        class Update(
            override val collection: String,
            override val id: String,
            /** Makes the new content of the old. It runs under the writer's lock, so no write comes in between. */
            val change: (PileValue.Object) -> PileValue.Object,
        ) : Change

        class Delete(
            override val collection: String,
            override val id: String,
        ) : Change
    }

    /** Turns the changes of one write into operations, each against what the ones before it left. */
    private inner class Resolution(
        private val snapshot: StorageSnapshot,
        /** The one reading of the device's clock that this write goes by. */
        private val wallMilliseconds: Long,
    ) {
        val operations = ArrayList<PileOperation>()
        val results = ArrayList<PileRecord?>()

        /** The records this write has touched so far: the record as it is now, or `null` when it is gone. */
        private val touched = HashMap<Pair<String, String>, PileRecord?>()

        private var firstStamp: HybridTimestamp? = null

        /** When this write's new records are first stored: the time of its first stamp. Only after a change got a version. */
        fun storedAt(): Instant = timeOf(firstStamp ?: error("no change of this write has a version yet"))

        private fun nextVersion(): HybridTimestamp {
            val version = hybridClock.next(wallMilliseconds)
            if (firstStamp == null) firstStamp = version
            return version
        }

        /** A `createdAt` that a write gives: checked, and cut to whole milliseconds. `null` when the write gives none. */
        private fun given(
            change: Change,
            createdAt: Instant?,
            isNew: Boolean = false,
        ): Instant? {
            if (createdAt == null) return null
            validator.createdAt(change.collection, if (isNew) null else change.id, createdAt, wallMilliseconds)
            return Instant.fromEpochMilliseconds(createdAt.toEpochMilliseconds())
        }

        fun resolve(change: Change) {
            validator.recordId(change.id)
            val current = current(change.collection, change.id)
            when (change) {
                is Change.Add -> {
                    validator.content(change.collection, null, change.data)
                    val createdAt = given(change, change.createdAt, isNew = true)
                    if (current != null) {
                        throw LakePileException.AlreadyExists(
                            "The id generator of this lake made the id '${printable(change.id)}', " +
                                "which already exists in collection '${change.collection}'.",
                            "An id generator has to return an id that was never used before.",
                        )
                    }
                    results.add(store(change, change.data, createdAt, replaced = null))
                }

                is Change.Insert -> {
                    validator.content(change.collection, change.id, change.data)
                    val createdAt = given(change, change.createdAt)
                    when {
                        current == null -> results.add(store(change, change.data, createdAt, replaced = null))

                        current.data != change.data -> throw LakePileException.AlreadyExists(
                            "Record '${printable(change.id)}' already exists in collection '${change.collection}', with other content.",
                            "Use put to replace the record, or patch to change some of its fields.",
                        )

                        createdAt != null && createdAt != current.createdAt -> throw LakePileException.AlreadyExists(
                            "Record '${printable(change.id)}' already exists in collection '${change.collection}', with another createdAt.",
                            "Use put to replace the record, or leave createdAt out to insert the record only when it is missing.",
                        )

                        else -> results.add(current)
                    }
                }

                is Change.Put -> {
                    validator.content(change.collection, change.id, change.data)
                    val createdAt = given(change, change.createdAt)
                    results.add(store(change, change.data, createdAt ?: current?.createdAt, replaced = current))
                }

                is Change.Patch -> {
                    if (current == null) throw notFound(change, "patched")
                    val patched = mergePatch(current.data, change.mergePatch)
                    validator.content(change.collection, change.id, patched)
                    results.add(store(change, patched, current.createdAt, replaced = current))
                }

                is Change.Update -> {
                    if (current == null) throw notFound(change, "updated")
                    val changed = change.change(current.data)
                    validator.content(change.collection, change.id, changed)
                    results.add(store(change, changed, current.createdAt, replaced = current))
                }

                is Change.Delete -> {
                    if (current != null) {
                        val version = nextVersion()
                        operations.add(
                            PileOperation.Delete(change.collection, change.id, version, current.createdAt, timeOf(version)),
                        )
                        touched[change.collection to change.id] = null
                    }
                    results.add(current)
                }
            }
        }

        private fun notFound(
            change: Change,
            done: String,
        ): LakePileException =
            LakePileException.NotFound(
                "Record '${printable(change.id)}' does not exist in collection '${change.collection}', so it cannot be $done.",
                "Use put to create a record or to replace one.",
            )

        private fun current(
            collection: String,
            id: String,
        ): PileRecord? {
            val key = collection to id
            if (key in touched) return touched[key]
            val row = snapshot.get(collection, id) ?: return null
            return if (row.deleted) null else recordOf(row)
        }

        /**
         * Writes a version of a record. [createdAt] is `null` for a new record whose write gives
         * none: it then gets the reading of the device's clock. [replaced] is the record this
         * version replaces, whose `ingestedAt` it keeps; a record that replaces none is first
         * stored now, as the engine will say too.
         */
        private fun store(
            change: Change,
            data: PileValue.Object,
            createdAt: Instant?,
            replaced: PileRecord?,
        ): PileRecord {
            val version = nextVersion()
            val record =
                PileRecord(
                    id = change.id,
                    data = data,
                    createdAt = createdAt ?: Instant.fromEpochMilliseconds(wallMilliseconds),
                    ingestedAt = replaced?.ingestedAt ?: storedAt(),
                    updatedAt = timeOf(version),
                    version = version,
                )
            operations.add(PileOperation.Put(change.collection, change.id, version, record.createdAt, record.updatedAt, data))
            touched[change.collection to change.id] = record
            return record
        }
    }

    /**
     * The time a version is written at is the time in its stamp: the wall clock, or the last
     * time handed out when the wall clock is behind it. So `updatedAt` never goes backwards.
     */
    private fun timeOf(version: HybridTimestamp): Instant = Instant.fromEpochMilliseconds(version.milliseconds)

    private inner class Collection(
        override val name: String,
    ) : PileCollection,
        OwnDispatcher {
        override suspend fun <T> onOwnDispatcher(work: () -> T): T {
            ensureOpen()
            return withContext(dispatcher) { work() }
        }

        override suspend fun add(
            data: PileValue.Object,
            createdAt: Instant?,
        ): PileRecord = single { Change.Add(name, idGenerator.nextId(), data, createdAt) }

        override suspend fun insert(draft: RecordDraft): PileRecord = single { Change.Insert(name, draft.id, draft.data, draft.createdAt) }

        override suspend fun put(draft: RecordDraft): PileRecord = single { Change.Put(name, draft.id, draft.data, draft.createdAt) }

        override suspend fun putAll(drafts: List<RecordDraft>): CommitInfo =
            write { drafts.map { Change.Put(name, it.id, it.data, it.createdAt) } }.commit

        override suspend fun get(id: String): PileRecord? {
            ensureOpen()
            validator.recordId(id)
            return read { snapshot ->
                val row = snapshot.get(name, id)
                if (row == null || row.deleted) null else recordOf(row)
            }
        }

        override suspend fun patch(
            id: String,
            mergePatch: PileValue.Object,
        ): PileRecord = single { Change.Patch(name, id, mergePatch) }

        override suspend fun update(
            id: String,
            change: (PileValue.Object) -> PileValue.Object,
        ): PileRecord = single { Change.Update(name, id, change) }

        override suspend fun delete(id: String): Boolean = write { listOf(Change.Delete(name, id)) }.results.single() != null

        override suspend fun clear(): Long {
            var deleted = 0L
            while (true) {
                val ids =
                    read { snapshot ->
                        snapshot
                            .scan(name, ScanSpec())
                            .take(limits.batchOperations)
                            .map { it.id }
                            .toList()
                    }
                if (ids.isEmpty()) return deleted
                deleted += write { ids.map { Change.Delete(name, it) } }.results.count { it != null }
            }
        }

        override suspend fun find(
            query: Query,
            params: QueryParams,
        ): List<PileRecord> =
            running(name, params, { checkQueryToRun(query, params, queryLimits, recordsOnly = true, checksOfALake(name)) }) {
                it.records(::recordOf)
            }

        override suspend fun find(
            damql: String,
            params: QueryParams,
            timeZone: String?,
        ): List<PileRecord> =
            running(name, params, { readQueryToRun(damql, params, queryLimits, recordsOnly = true, checksOfALake(name, timeZone)) }) {
                it.records(::recordOf)
            }

        override suspend fun deleteWhere(
            condition: Expr,
            params: QueryParams,
            timeZone: String?,
        ): Long =
            deleteFound {
                running(
                    name,
                    params,
                    { checkConditionToRun(condition, params, queryLimits, checksOfALake(name, timeZone)) },
                ) { it.idsToDelete() }
            }

        override suspend fun deleteWhere(
            condition: String,
            params: QueryParams,
            timeZone: String?,
        ): Long =
            deleteFound {
                running(
                    name,
                    params,
                    { readConditionToRun(condition, params, queryLimits, checksOfALake(name, timeZone)) },
                ) { it.idsToDelete() }
            }

        /** Finds the records first, all of them, and only then deletes: in steps of at most one batch, each of which happens as a whole. */
        private suspend fun deleteFound(find: suspend () -> List<String>): Long {
            var deleted = 0L
            for (batch in find().chunked(limits.batchOperations)) {
                deleted += write { batch.map { Change.Delete(name, it) } }.results.count { it != null }
            }
            return deleted
        }

        override suspend fun describe(): CollectionSchema {
            ensureOpen()
            return withContext(dispatcher) {
                ensureOpen()
                val job = coroutineContext[Job]
                engine.snapshot().use { snapshot -> describeCollection(snapshot, name, queryLimits, timeSource, job) }
            }
        }

        private suspend fun single(change: () -> Change): PileRecord = write { listOf(change()) }.results.single()!!
    }

    /** The changes of one `batch { }`, collected while its block runs. Once the block has ended nothing can be added. */
    private inner class Batch : BatchScope {
        val changes = ArrayList<Change>()

        @Volatile
        private var ended = false

        fun end() {
            ended = true
        }

        private fun ensureRunning() {
            if (ended) {
                throw LakePileException.Conflict(
                    "This batch has ended, and nothing can be added to it any more.",
                    "Make every change of a batch inside the block of batch { }.",
                )
            }
        }

        override fun collection(name: String): BatchCollection {
            ensureRunning()
            validator.collectionName(name)
            return object : BatchCollection {
                override fun add(
                    data: PileValue.Object,
                    createdAt: Instant?,
                ): String {
                    ensureRunning()
                    val id = idGenerator.nextId()
                    changes.add(Change.Add(name, id, data, createdAt))
                    return id
                }

                override fun insert(draft: RecordDraft) {
                    ensureRunning()
                    changes.add(Change.Insert(name, draft.id, draft.data, draft.createdAt))
                }

                override fun put(draft: RecordDraft) {
                    ensureRunning()
                    changes.add(Change.Put(name, draft.id, draft.data, draft.createdAt))
                }

                override fun patch(
                    id: String,
                    mergePatch: PileValue.Object,
                ) {
                    ensureRunning()
                    changes.add(Change.Patch(name, id, mergePatch))
                }

                override fun delete(id: String) {
                    ensureRunning()
                    changes.add(Change.Delete(name, id))
                }
            }
        }
    }

    private companion object {
        const val SYSTEM_PREFIX = "_"
    }
}

/** What this lake checks about a query before it runs it: its source, and that its time zone is one the device knows. */
@OptIn(InternalLakePileApi::class)
private fun checksOfALake(
    collection: String?,
    timeZone: String? = null,
): RunChecks = RunChecks(collection, timeZone) { Calendar.names }
