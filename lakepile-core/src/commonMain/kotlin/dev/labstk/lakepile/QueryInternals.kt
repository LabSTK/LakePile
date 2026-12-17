package dev.labstk.lakepile

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

// What the lake that runs queries needs from this module and no application does.

/** The name of a column: the one it was given, or the one that is made from its expression, or `null` when none can be made. */
@InternalLakePileApi
public fun columnName(column: Named): String? = column.name ?: derivedName(column.expr)

/** The name of the column of an aggregate: the one it was given, or the one that is made from its function and arguments. */
@InternalLakePileApi
public fun columnName(aggregate: Aggregate): String = derivedName(aggregate)

/** A copy of [list] that cannot be changed, also not through a cast or from Java. */
@InternalLakePileApi
public fun <T> readOnly(list: List<T>): List<T> = frozen(list)

/** The size of [value] as the data model counts the size of a record: the bytes of its compact JSON as UTF-8. */
@InternalLakePileApi
public fun jsonBytes(value: PileValue): Long {
    val sink = CountingJsonSink()
    writeJson(value, sink, plain = false)
    return sink.bytes
}

/** The time that many milliseconds after 1970-01-01T00:00:00Z, or `null` when it lies outside the years 0000 to 9999. */
@InternalLakePileApi
public fun timeOfMilliseconds(milliseconds: Long): PileValue.Time? =
    if (milliseconds in MIN_TIME_MILLISECONDS..MAX_TIME_MILLISECONDS) PileValue.Time(Instant.fromEpochMilliseconds(milliseconds)) else null

/** Reads a time in the form of RFC 3339 with `Z` or an offset, as the data model reads one, or gives `null`. Never fails. */
@InternalLakePileApi
public fun readTime(text: String): PileValue.Time? = parseTime(text)?.let { PileValue.Time(it) }

/** The length of [text] in bytes of UTF-8. */
@InternalLakePileApi
public fun utf8Bytes(text: String): Long = maxOf(utf8Length(text), 0).toLong()

/** A collection that does its work on a dispatcher of its lake, and can do a piece of work for somebody else there. */
@InternalLakePileApi
public interface OwnDispatcher {
    /** Runs [work] where the collection does its own. Fails with `closed` when the lake is closed. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun <T> onOwnDispatcher(work: () -> T): T
}
