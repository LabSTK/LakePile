package dev.labstk.lakepile

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/**
 * A lake: collections of records. A lake on this device and a lake on a server are used through
 * this same interface.
 *
 * Every call is safe from the main thread. Close the lake when done with it; a call after
 * [close] fails with `closed`.
 *
 * A write that is cancelled while it runs is made as a whole or not at all, and its caller cannot
 * know which of the two. To be sure, write again with [PileCollection.insert] or
 * [PileCollection.put], which can be repeated. [PileCollection.add] cannot: it would store a second
 * record.
 */
public interface LakePile : AutoCloseable {
    /**
     * The collection named [name]. Nothing is created by asking: a collection exists once it
     * holds a record. A name that is not valid fails with `invalid_argument`.
     */
    @Throws(LakePileException::class)
    public fun collection(name: String): PileCollection

    /** The collections of this lake, by name. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun collections(): List<CollectionInfo>

    /**
     * Removes the collection [name] with everything in it, also what the lake keeps of records that
     * were deleted. Does nothing when there is no such collection.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun dropCollection(name: String)

    /**
     * Makes several changes, to one collection or to several, as one: either all of them
     * happen or none does. A change that fails (`already_exists`, `not_found`) makes the whole
     * batch fail.
     *
     * The block collects the changes and waits for nothing. It runs while the lake holds its writer,
     * so a write made in it in any other way, through `runBlocking` for one, waits for itself, and
     * every later write waits with it.
     */
    @Throws(LakePileException::class, CancellationException::class)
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
     *
     * [timeZone] is the time zone the query runs in, such as `"Europe/Warsaw"`: where its days,
     * weeks, months and years begin, and what a time without a zone in it means. Like a parameter
     * it is handed over next to the text. Default `null`: the zone that the text sets, and UTC
     * when it sets none. A zone that the lake does not know fails with `invalid_query`, and so
     * does one that differs from the zone the text sets.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun query(
        damql: String,
        vararg params: Pair<String, Any?>,
        timeZone: String? = null,
    ): QueryResult = query(damql, queryParamsOf(*params), timeZone)

    /**
     * Runs a query that is written as DamQL text, with the values of its parameters as
     * [QueryParams]. [timeZone] is the time zone it runs in. Default `null`: the one the text
     * sets, and UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun query(
        damql: String,
        params: QueryParams,
        timeZone: String? = null,
    ): QueryResult

    /** Runs a query that was built in Kotlin (`query("workouts") { … }`), as [query] runs text. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun query(
        query: Query,
        params: QueryParams = QueryParams.Empty,
    ): QueryResult

    /**
     * Runs a query as [query] does and gives, in place of its rows, what the lake did to answer
     * it: the steps, with the number of rows that went through each. It costs what running the
     * query costs, and is held to the same limits but one: it gives no rows, so `rowsReturned`
     * does not hold for it.
     *
     * [timeZone] is the time zone the query runs in. Default `null`: the one the text sets, and
     * UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun explain(
        damql: String,
        vararg params: Pair<String, Any?>,
        timeZone: String? = null,
    ): QueryExplanation = explain(damql, queryParamsOf(*params), timeZone)

    /**
     * Explains a query that is written as DamQL text, with the values of its parameters as
     * [QueryParams]. [timeZone] is the time zone it runs in. Default `null`: the one the text
     * sets, and UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun explain(
        damql: String,
        params: QueryParams,
        timeZone: String? = null,
    ): QueryExplanation

    /** Explains a query that was built in Kotlin, as [explain] explains text. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun explain(
        query: Query,
        params: QueryParams = QueryParams.Empty,
    ): QueryExplanation

    /** What this lake is: its id and its limits. */
    @Throws(LakePileException::class, CancellationException::class)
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
    @Throws(LakePileException::class, CancellationException::class)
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
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun insert(draft: RecordDraft): PileRecord

    /**
     * Stores a record whether or not the id exists: an existing record is replaced.
     *
     * A record that is replaced keeps its `ingestedAt`. It keeps its `createdAt` as well, unless
     * the draft gives one.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun put(draft: RecordDraft): PileRecord

    /** Stores all [drafts] as [put] does, as one: either all of them are stored or none is. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun putAll(drafts: List<RecordDraft>): CommitInfo

    /** The record with this [id], or `null` when there is none. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun get(id: String): PileRecord?

    /**
     * Changes some fields of the record [id] by a JSON merge patch (RFC 7396): a field in
     * [mergePatch] replaces the one in the record, an object is merged field by field, and a
     * field set to null is removed. Fails with `not_found` when the record does not exist.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun patch(
        id: String,
        mergePatch: PileValue.Object,
    ): PileRecord

    /**
     * Replaces the content of the record [id] by what [change] makes of it, and gives the record as
     * it is then:
     *
     * `counters.update("visits") { data -> pileObject { "count" to (data["count"] as PileValue.Int).value + 1 } }`
     *
     * Reading and writing are one step: no other write of this lake comes between them, so two
     * callers that change the same record at the same time both count. With [get] and then [put]
     * the later of the two would undo the other.
     *
     * The record keeps its `createdAt` and its `ingestedAt`. What [change] gives is checked like
     * the content of every other write. When [change] throws, nothing is changed and the call fails
     * with what it threw. A record that does not exist fails with `not_found`, and [change] is not
     * run.
     *
     * [change] works out the new content and does nothing else. It calls nothing on the lake,
     * because it runs while the lake holds its writer. It can be run more than once: a lake on a
     * server runs it again when another write came first.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun update(
        id: String,
        change: (PileValue.Object) -> PileValue.Object,
    ): PileRecord

    /** Deletes the record [id]. Returns `false`, and changes nothing, when there is none. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun delete(id: String): Boolean

    /**
     * Deletes every record and keeps the collection. Returns how many were deleted. A very large
     * collection is emptied in several steps; when the call fails halfway, call it again.
     *
     * The lake keeps a small mark of every record that was deleted, here and by [delete], so that an
     * old copy of it that arrives later does not bring it back. The marks stay until the collection
     * is dropped: to start over with data that nobody else has, use [LakePile.dropCollection].
     */
    @Throws(LakePileException::class, CancellationException::class)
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
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        query: Query = Query.All,
        params: QueryParams = QueryParams.Empty,
    ): List<PileRecord>

    /**
     * The records that a query written as DamQL text gives, with the values of its parameters as
     * pairs: `workouts.find("where activity == :activity | limit 20", "activity" to "run")`.
     *
     * [timeZone] is the time zone the query runs in. Default `null`: the one the text sets, and
     * UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        damql: String,
        vararg params: Pair<String, Any?>,
        timeZone: String? = null,
    ): List<PileRecord> = find(damql, queryParamsOf(*params), timeZone)

    /**
     * The records that a query written as DamQL text gives, with the values of its parameters as
     * [QueryParams]. [timeZone] is the time zone it runs in. Default `null`: the one the text
     * sets, and UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        damql: String,
        params: QueryParams,
        timeZone: String? = null,
    ): List<PileRecord>

    /**
     * The records that a query built here gives:
     *
     * `workouts.find { where { field("activity") eq "run" }; sortByDesc(createdAt); limit(20) }`
     *
     * The block takes what `query("…") { }` takes, without the name of the collection: it is the
     * one the call is made on. A condition that is written outside `where { }` fails with
     * `invalid_query`.
     */
    @Throws(LakePileException::class, CancellationException::class)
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
     * `invalid_query`: it would empty the collection, which [clear] does by its name. So does a
     * parameter in [params] that the condition does not use: a colon that was forgotten
     * (`owner == owner`) makes a condition that is true for every record.
     *
     * [timeZone] is the time zone of the condition, such as `"Europe/Warsaw"`. A time without a
     * zone in the condition (`@2026-01-01`) is a time on a clock there, so it decides what is
     * deleted. Default `null`: UTC. A zone that the lake does not know fails with `invalid_query`.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun deleteWhere(
        condition: Expr,
        params: QueryParams = QueryParams.Empty,
        timeZone: String? = null,
    ): Long

    /**
     * Deletes by a condition written as DamQL text, with the values of its parameters as pairs:
     * `workouts.deleteWhere("activity == :activity", "activity" to "test")`.
     *
     * [timeZone] is the time zone of the condition:
     * `workouts.deleteWhere("_createdAt < @2026-01-01", timeZone = "Europe/Warsaw")` deletes what
     * was made before the new year began in Warsaw. Default `null`: UTC.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun deleteWhere(
        condition: String,
        vararg params: Pair<String, Any?>,
        timeZone: String? = null,
    ): Long = deleteWhere(condition, queryParamsOf(*params), timeZone)

    /**
     * Deletes by a condition written as DamQL text, with the values of its parameters as
     * [QueryParams]. [timeZone] is the time zone of the condition. Default `null`: UTC.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun deleteWhere(
        condition: String,
        params: QueryParams,
        timeZone: String? = null,
    ): Long

    /**
     * Deletes by a condition built here: `workouts.deleteWhere { field("activity") eq "test" }`.
     * The block takes what `where { }` takes, and gives its last line: several conditions are
     * joined with `and`. One that is left out fails with `invalid_query`, and nothing is deleted.
     * [timeZone] is the time zone of the condition. Default `null`: UTC.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun deleteWhere(
        timeZone: String? = null,
        condition: ExprScope.() -> Expr,
    ): Long = deleteWhere(conditionOf(condition), timeZone = timeZone)

    /**
     * What the records of this collection hold: every field at the top of their content and one
     * level below it, with the kinds of value it holds and the number of records it is in. The
     * lake finds it by reading the records, as many as its limits on running a query allow.
     */
    @Throws(LakePileException::class, CancellationException::class)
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
    @Throws(LakePileException::class)
    public fun collection(name: String): BatchCollection
}

/**
 * A collection inside a [LakePile.batch]. The calls mean what they mean on a [PileCollection],
 * and each sees the changes made before it in the same batch.
 */
public interface BatchCollection {
    /** Adds a new record with an id made by the lake, and returns that id. [createdAt] is as in [PileCollection.add]. */
    @Throws(LakePileException::class)
    public fun add(
        data: PileValue.Object,
        createdAt: Instant? = null,
    ): String

    /** Stores a new record and never overwrites; with other content under the same id the batch fails with `already_exists`. */
    @Throws(LakePileException::class)
    public fun insert(draft: RecordDraft)

    /** Stores a record whether or not the id exists. */
    @Throws(LakePileException::class)
    public fun put(draft: RecordDraft)

    /** Changes some fields of the record [id] by a JSON merge patch; the batch fails with `not_found` when there is no such record. */
    @Throws(LakePileException::class)
    public fun patch(
        id: String,
        mergePatch: PileValue.Object,
    )

    /** Deletes the record [id], when there is one. */
    @Throws(LakePileException::class)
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
    @Throws(LakePileException::class, CancellationException::class)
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
@Throws(LakePileException::class)
public fun LakePile.admin(): LakePileAdmin =
    this as? LakePileAdmin ?: throw LakePileException.InvalidArgument(
        "This lake has no maintenance side.",
        "Only a lake on this device has one. On a server, maintenance is done through the server's own tools.",
    )
