package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * A lake: collections of records. A lake on this device and a lake on a server are used through
 * this same interface.
 *
 * Every call is safe from the main thread. Close the lake when done with it; a call after
 * [close] fails with `closed`.
 */
public interface LakePile : AutoCloseable {
    /**
     * The collection named [name]. Nothing is created by asking: a collection exists once it
     * holds a record. A name that is not valid fails with `invalid_argument`.
     */
    public fun collection(name: String): PileCollection

    /** The collections of this lake, by name. */
    public suspend fun collections(): List<CollectionInfo>

    /** Removes the collection [name] with everything in it. Does nothing when there is no such collection. */
    public suspend fun dropCollection(name: String)

    /**
     * Makes several changes, to one collection or to several, as one: either all of them
     * happen or none does. A change that fails (`already_exists`, `not_found`) makes the whole
     * batch fail.
     */
    public suspend fun batch(block: BatchScope.() -> Unit): CommitInfo

    /** What this lake is: its id and its limits. */
    public suspend fun info(): LakeInfo

    /** Closes the lake. Closing it again does nothing. */
    override fun close()

    /** Where the ways to get a lake are found: `LakePile.inMemory()` and, later, the others. */
    public companion object
}

/** One collection of a lake: records, each with an id of its own. */
public interface PileCollection {
    /** The name of the collection. */
    public val name: String

    /**
     * Stores [data] as a new record with an id made by the lake. An id that exists is never reused.
     *
     * [createdAt] says when the data was made, at its source. Default `null`: the time of the
     * lake's clock. A given time is cut to whole milliseconds, and one that is further ahead of
     * the lake's clock than [PileLimits.aheadOfClock] fails with `invalid_argument`.
     */
    public suspend fun add(
        data: PileValue.Object,
        createdAt: Instant? = null,
    ): PileRecord

    /**
     * Stores a new record and never overwrites: when the id exists with the same content, nothing
     * changes and the existing record is returned; with other content it fails with `already_exists`.
     *
     * A draft that gives a `createdAt` is the same as the existing record only when the record
     * has that `createdAt` too.
     */
    public suspend fun insert(draft: RecordDraft): PileRecord

    /**
     * Stores a record whether or not the id exists: an existing record is replaced.
     *
     * A record that is replaced keeps its `ingestedAt`. It keeps its `createdAt` as well, unless
     * the draft gives one.
     */
    public suspend fun put(draft: RecordDraft): PileRecord

    /** Stores all [drafts] as [put] does, as one: either all of them are stored or none is. */
    public suspend fun putAll(drafts: List<RecordDraft>): CommitInfo

    /** The record with this [id], or `null` when there is none. */
    public suspend fun get(id: String): PileRecord?

    /**
     * Changes some fields of the record [id] by a JSON merge patch (RFC 7396): a field in
     * [mergePatch] replaces the one in the record, an object is merged field by field, and a
     * field set to null is removed. Fails with `not_found` when the record does not exist.
     */
    public suspend fun patch(
        id: String,
        mergePatch: PileValue.Object,
    ): PileRecord

    /** Deletes the record [id]. Returns `false`, and changes nothing, when there is none. */
    public suspend fun delete(id: String): Boolean

    /**
     * Deletes every record and keeps the collection. Returns how many were deleted. A very large
     * collection is emptied in several steps; when the call fails halfway, call it again.
     */
    public suspend fun clear(): Long
}

/**
 * The changes of one [LakePile.batch]. Nothing is written until the block has ended. Once it has,
 * this scope and every collection taken from it fail with `conflict`: a change made then would
 * belong to no batch.
 */
@PileValueDsl
public interface BatchScope {
    /** The collection named [name], for changes that are part of this batch. */
    public fun collection(name: String): BatchCollection
}

/**
 * A collection inside a [LakePile.batch]. The calls mean what they mean on a [PileCollection],
 * and each sees the changes made before it in the same batch.
 */
public interface BatchCollection {
    /** Adds a new record with an id made by the lake, and returns that id. [createdAt] is as in [PileCollection.add]. */
    public fun add(
        data: PileValue.Object,
        createdAt: Instant? = null,
    ): String

    /** Stores a new record and never overwrites; with other content under the same id the batch fails with `already_exists`. */
    public fun insert(draft: RecordDraft)

    /** Stores a record whether or not the id exists. */
    public fun put(draft: RecordDraft)

    /** Changes some fields of the record [id] by a JSON merge patch; the batch fails with `not_found` when there is no such record. */
    public fun patch(
        id: String,
        mergePatch: PileValue.Object,
    )

    /** Deletes the record [id], when there is one. */
    public fun delete(id: String)
}

/** A collection, as [LakePile.collections] lists it. */
public data class CollectionInfo(
    /** The name of the collection. */
    val name: String,
    /** How many records it holds, not counting deleted ones. */
    val records: Long,
)

/** What a write did. */
public data class CommitInfo(
    /** The number the lake gave this write. Every write of a lake has a larger number than the one before. */
    val sequence: Long,
    /** How many records were written or deleted. */
    val changes: Int,
)

/** What a lake is. */
public data class LakeInfo(
    /** The id of the lake: random, and fixed when the lake is created. A lake that is created again has a new one. */
    val id: String,
    /** The limits the lake puts on what is written to it. */
    val limits: PileLimits,
)

/**
 * The maintenance side of a lake. A lake on this device has it; get it with [admin].
 *
 * More of it arrives with the storage on disk.
 */
@ExperimentalLakePileApi
public interface LakePileAdmin {
    /**
     * Applies changes that already carry their version, as an import or another copy of the lake
     * hands them over. For each record the larger version wins, and a change that is already
     * there is skipped, so applying the same changes twice or in another order ends in the same
     * state.
     *
     * A change whose version is further ahead of this lake's clock than
     * [PileLimits.aheadOfClock] is refused with `invalid_argument`, and nothing is applied:
     * accepted, it would push every later write of this lake into the future. A change whose
     * `createdAt` is that far ahead is refused in the same way. Set [acceptVersionsFromTheFuture]
     * only to restore data that a machine with a wrong clock stamped; it lifts both checks.
     *
     * A change whose `updatedAt` is not the time in its version is always refused.
     *
     * A record that the changes bring gets this lake's clock as its `ingestedAt`; a record this
     * lake holds already keeps the one it has.
     */
    public suspend fun apply(
        operations: List<PileOperation>,
        acceptVersionsFromTheFuture: Boolean = false,
    ): CommitInfo
}

/**
 * The maintenance side of this lake. Fails with `invalid_argument` for a lake that has none, such
 * as a lake on a server.
 */
@ExperimentalLakePileApi
public fun LakePile.admin(): LakePileAdmin =
    this as? LakePileAdmin ?: throw LakePileException.InvalidArgument(
        "This lake has no maintenance side.",
        "Only a lake on this device has one. On a server, maintenance is done through the server's own tools.",
    )
