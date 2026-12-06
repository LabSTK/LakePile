package dev.labstk.lakepile.engine

import dev.labstk.lakepile.BatchCollection
import dev.labstk.lakepile.BatchScope
import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.CommitInfo
import dev.labstk.lakepile.ExperimentalLakePileApi
import dev.labstk.lakepile.HybridLogicalClock
import dev.labstk.lakepile.IdGenerator
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakeInfo
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileAdmin
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileCollection
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValidator
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.printable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * A lake on this device, on top of a [StorageEngine].
 *
 * It is the one writer of the lake. Every write is turned into operations here, under one lock:
 * the record's current version is read, the new version gets its stamp from the hybrid logical
 * clock, and the operations of one call are committed together. Reads take no lock; they look
 * at a snapshot.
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
    private val lakeId: String,
) : LakePile,
    LakePileAdmin,
    SystemAccess {
    private val validator = PileValidator(limits)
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

    override suspend fun info(): LakeInfo {
        ensureOpen()
        return LakeInfo(lakeId, limits)
    }

    override suspend fun apply(
        operations: List<PileOperation>,
        acceptVersionsFromTheFuture: Boolean,
    ): CommitInfo {
        ensureOpen()
        return withContext(dispatcher) {
            validator.batchSize(operations.size)
            for (operation in operations) validator.operation(operation)
            writer.withLock {
                ensureOpen()
                if (operations.isEmpty()) return@withLock CommitInfo(engine.snapshot().use { it.sequence }, 0)
                if (!acceptVersionsFromTheFuture) refuseVersionsFromTheFuture(operations)
                hybridClock.observe(operations.maxOf { it.version })
                val result = engine.commit(operations.map(::inWholeMilliseconds))
                CommitInfo(result.sequence, result.applied)
            }
        }
    }

    private fun refuseVersionsFromTheFuture(operations: List<PileOperation>) {
        val latestAccepted = hybridClock.wallMilliseconds() + limits.versionAhead.inWholeMilliseconds
        val tooFar = operations.firstOrNull { it.version.milliseconds > latestAccepted } ?: return
        throw LakePileException.InvalidArgument(
            "The version of record '${printable(tooFar.id)}' in collection '${tooFar.collection}' is more than " +
                "${limits.versionAhead} ahead of this lake's clock.",
            "Check the clock of the machine the change comes from. To restore data that a wrong clock stamped, " +
                "pass acceptVersionsFromTheFuture = true.",
        )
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
                    val resolution = Resolution(snapshot)
                    for (change in wanted) resolution.resolve(change)
                    val sequence = if (resolution.operations.isEmpty()) snapshot.sequence else engine.commit(resolution.operations).sequence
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
        ) : Change

        class Insert(
            override val collection: String,
            override val id: String,
            val data: PileValue.Object,
        ) : Change

        class Put(
            override val collection: String,
            override val id: String,
            val data: PileValue.Object,
        ) : Change

        class Patch(
            override val collection: String,
            override val id: String,
            val mergePatch: PileValue.Object,
        ) : Change

        class Delete(
            override val collection: String,
            override val id: String,
        ) : Change
    }

    /** Turns the changes of one write into operations, each against what the ones before it left. */
    private inner class Resolution(
        private val snapshot: StorageSnapshot,
    ) {
        val operations = ArrayList<PileOperation>()
        val results = ArrayList<PileRecord?>()

        /** The records this write has touched so far: the record as it is now, or `null` when it is gone. */
        private val touched = HashMap<Pair<String, String>, PileRecord?>()

        fun resolve(change: Change) {
            validator.recordId(change.id)
            val current = current(change.collection, change.id)
            when (change) {
                is Change.Add -> {
                    validator.content(change.collection, null, change.data)
                    if (current != null) {
                        throw LakePileException.AlreadyExists(
                            "The id generator of this lake made the id '${printable(change.id)}', " +
                                "which already exists in collection '${change.collection}'.",
                            "An id generator has to return an id that was never used before.",
                        )
                    }
                    results.add(store(change, change.data, createdAt = null))
                }

                is Change.Insert -> {
                    validator.content(change.collection, change.id, change.data)
                    when {
                        current == null -> results.add(store(change, change.data, createdAt = null))

                        current.data == change.data -> results.add(current)

                        else -> throw LakePileException.AlreadyExists(
                            "Record '${printable(change.id)}' already exists in collection '${change.collection}', with other content.",
                            "Use put to replace the record, or patch to change some of its fields.",
                        )
                    }
                }

                is Change.Put -> {
                    validator.content(change.collection, change.id, change.data)
                    results.add(store(change, change.data, createdAt = current?.createdAt))
                }

                is Change.Patch -> {
                    if (current == null) {
                        throw LakePileException.NotFound(
                            "Record '${printable(
                                change.id,
                            )}' does not exist in collection '${change.collection}', so it cannot be patched.",
                            "Use put to create a record or to replace one.",
                        )
                    }
                    val patched = mergePatch(current.data, change.mergePatch)
                    validator.content(change.collection, change.id, patched)
                    results.add(store(change, patched, createdAt = current.createdAt))
                }

                is Change.Delete -> {
                    if (current != null) {
                        val version = hybridClock.next()
                        operations.add(
                            PileOperation.Delete(change.collection, change.id, version, current.createdAt, timeOf(version)),
                        )
                        touched[change.collection to change.id] = null
                    }
                    results.add(current)
                }
            }
        }

        private fun current(
            collection: String,
            id: String,
        ): PileRecord? {
            val key = collection to id
            if (key in touched) return touched[key]
            val row = snapshot.get(collection, id) ?: return null
            return if (row.deleted) null else PileRecord(row.id, row.payload(), row.createdAt, row.updatedAt, row.version)
        }

        private fun store(
            change: Change,
            data: PileValue.Object,
            createdAt: Instant?,
        ): PileRecord {
            val version = hybridClock.next()
            val now = timeOf(version)
            val record = PileRecord(change.id, data, createdAt ?: now, now, version)
            operations.add(PileOperation.Put(change.collection, change.id, version, record.createdAt, now, data))
            touched[change.collection to change.id] = record
            return record
        }

        /**
         * The time a version is written at is the time in its stamp: the wall clock, or the last
         * time handed out when the wall clock is behind it. So `updatedAt` never goes backwards.
         */
        private fun timeOf(version: dev.labstk.lakepile.HybridTimestamp): Instant = Instant.fromEpochMilliseconds(version.milliseconds)
    }

    private inner class Collection(
        override val name: String,
    ) : PileCollection {
        override suspend fun add(data: PileValue.Object): PileRecord = single { Change.Add(name, idGenerator.nextId(), data) }

        override suspend fun insert(draft: RecordDraft): PileRecord = single { Change.Insert(name, draft.id, draft.data) }

        override suspend fun put(draft: RecordDraft): PileRecord = single { Change.Put(name, draft.id, draft.data) }

        override suspend fun putAll(drafts: List<RecordDraft>): CommitInfo =
            write { drafts.map { Change.Put(name, it.id, it.data) } }.commit

        override suspend fun get(id: String): PileRecord? {
            ensureOpen()
            validator.recordId(id)
            return read { snapshot ->
                val row = snapshot.get(name, id)
                if (row == null || row.deleted) null else PileRecord(row.id, row.payload(), row.createdAt, row.updatedAt, row.version)
            }
        }

        override suspend fun patch(
            id: String,
            mergePatch: PileValue.Object,
        ): PileRecord = single { Change.Patch(name, id, mergePatch) }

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
                override fun add(data: PileValue.Object): String {
                    ensureRunning()
                    val id = idGenerator.nextId()
                    changes.add(Change.Add(name, id, data))
                    return id
                }

                override fun insert(draft: RecordDraft) {
                    ensureRunning()
                    changes.add(Change.Insert(name, draft.id, draft.data))
                }

                override fun put(draft: RecordDraft) {
                    ensureRunning()
                    changes.add(Change.Put(name, draft.id, draft.data))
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
