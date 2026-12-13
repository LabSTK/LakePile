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

    /**
     * Runs a query that is written as DamQL text, and gives its rows.
     *
     * `lake.query("from workouts | where activity == :activity | limit 5", "activity" to "run")`
     *
     * [params] are the values of the parameters the text uses (`:activity`), each a name and
     * anything [PileValue.of] accepts. A value is handed over next to the text and is never made
     * part of it.
     *
     * A text that is not a query, a query that uses a parameter that was not given, and one that
     * names no collection fail with `invalid_query` before a record is read; the failure carries
     * the `diagnostics`. A query that goes beyond a limit of the lake ([QueryLimits]) fails with
     * `limit_exceeded` and gives nothing: no result is ever cut off.
     *
     * A query that does not sort gives its rows in the order in which the lake first stored
     * their records.
     */
    public suspend fun query(
        damql: String,
        vararg params: Pair<String, Any?>,
    ): QueryResult = query(damql, queryParamsOf(*params))

    /** Runs a query that is written as DamQL text, with the values of its parameters as [QueryParams]. */
    public suspend fun query(
        damql: String,
        params: QueryParams,
    ): QueryResult

    /** Runs a query that was built in Kotlin (`query("workouts") { … }`), as [query] runs text. */
    public suspend fun query(
        query: Query,
        params: QueryParams = QueryParams.Empty,
    ): QueryResult

    /**
     * Runs a query as [query] does and gives, in place of its rows, what the lake did to answer
     * it: the steps, with the number of rows that went through each. It costs what running the
     * query costs, and is held to the same limits.
     */
    public suspend fun explain(
        damql: String,
        vararg params: Pair<String, Any?>,
    ): QueryExplanation = explain(damql, queryParamsOf(*params))

    /** Explains a query that is written as DamQL text, with the values of its parameters as [QueryParams]. */
    public suspend fun explain(
        damql: String,
        params: QueryParams,
    ): QueryExplanation

    /** Explains a query that was built in Kotlin, as [explain] explains text. */
    public suspend fun explain(
        query: Query,
        params: QueryParams = QueryParams.Empty,
    ): QueryExplanation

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

    /**
     * The records of this collection that a query gives, in the order of the query. Default: every
     * record, in the order in which the lake first stored them.
     *
     * The collection is the source, so the query names none (`find { where { … }; limit(20) }`),
     * or names this collection. Records come from a query of `where`, `sort` and `limit` stages
     * only: any other stage fails with `invalid_query` and a hint to ask the lake for rows.
     *
     * More records than the limit `rowsReturned` of the lake ([QueryLimits]) fail with
     * `limit_exceeded`: no list is ever cut off.
     */
    public suspend fun find(
        query: Query = Query.All,
        params: QueryParams = QueryParams.Empty,
    ): List<PileRecord>

    /**
     * The records that a query written as DamQL text gives, with the values of its parameters as
     * pairs: `workouts.find("where activity == :activity | limit 20", "activity" to "run")`.
     */
    public suspend fun find(
        damql: String,
        vararg params: Pair<String, Any?>,
    ): List<PileRecord> = find(damql, queryParamsOf(*params))

    /** The records that a query written as DamQL text gives, with the values of its parameters as [QueryParams]. */
    public suspend fun find(
        damql: String,
        params: QueryParams,
    ): List<PileRecord>

    /**
     * The records that a query built here gives:
     *
     * `workouts.find { where { field("activity") eq "run" }; sortByDesc(createdAt); limit(20) }`
     *
     * The block takes what `query("…") { }` takes, without the name of the collection: it is the
     * one the call is made on.
     */
    public suspend fun find(block: QueryBuilder.() -> Unit): List<PileRecord> = find(QueryBuilder(null).apply(block).build())

    /**
     * Deletes the records for which [condition] is true, and returns how many were deleted.
     *
     * The lake first finds the records, within the limits on running a query, and deletes
     * nothing before it has found them all. Many records are deleted in several steps; when the
     * call fails halfway, call it again.
     *
     * A record that was found is deleted by its id, whatever became of it since: also when it was
     * written again before the delete, and the condition is no longer true for it.
     *
     * A condition that is true without looking at a record (`true`, `1 == 1`) fails with
     * `invalid_query`: it would empty the collection, which [clear] does by its name.
     */
    public suspend fun deleteWhere(
        condition: Expr,
        params: QueryParams = QueryParams.Empty,
    ): Long

    /**
     * Deletes by a condition written as DamQL text, with the values of its parameters as pairs:
     * `workouts.deleteWhere("activity == :activity", "activity" to "test")`.
     */
    public suspend fun deleteWhere(
        condition: String,
        vararg params: Pair<String, Any?>,
    ): Long = deleteWhere(condition, queryParamsOf(*params))

    /** Deletes by a condition written as DamQL text, with the values of its parameters as [QueryParams]. */
    public suspend fun deleteWhere(
        condition: String,
        params: QueryParams,
    ): Long

    /**
     * Deletes by a condition built here: `workouts.deleteWhere { field("activity") eq "test" }`.
     * The block takes what `where { }` takes.
     */
    public suspend fun deleteWhere(condition: ExprScope.() -> Expr): Long = deleteWhere(ExprScope().condition())

    /**
     * What the records of this collection hold: every field at the top of their content and one
     * level below it, with the kinds of value it holds and the number of records it is in. The
     * lake finds it by reading the records, as many as its limits on running a query allow.
     */
    public suspend fun describe(): CollectionSchema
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
    /** The limits the lake puts on a query. Default: [QueryLimits.Default]. */
    val queryLimits: QueryLimits = QueryLimits.Default,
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
