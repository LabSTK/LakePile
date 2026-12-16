package dev.labstk.lakepile

import kotlin.time.Instant

private const val LONGEST_NAME = 128

private val WINDOWS_DEVICE_NAMES =
    setOf("CON", "PRN", "AUX", "NUL") + (1..9).map { "COM$it" } + (1..9).map { "LPT$it" }

internal const val NAME_HINT =
    "A name has 1 to $LONGEST_NAME characters: letters a-z and A-Z, digits, '_', '.' and '-'. " +
        "It starts with a letter or a digit and does not end with '.'."

/** Whether [name] can be the name of a collection that an application uses. */
internal fun isCollectionName(name: String): Boolean {
    if (name.isEmpty() || name.length > LONGEST_NAME || name.endsWith('.')) return false
    if (!isLetterOrDigit(name[0])) return false
    return name.all { isLetterOrDigit(it) || it == '_' || it == '.' || it == '-' }
}

private fun isLetterOrDigit(character: Char): Boolean = character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9'

/**
 * The one place that decides whether a name, an id or a record may enter a lake. Every way in
 * (the Kotlin API, a server, an import, another copy of the lake) goes through it, with the
 * [limits] of the lake.
 *
 * Each function returns normally or throws `invalid_argument` or `limit_exceeded`. No message
 * contains the content of a record.
 */
@InternalLakePileApi
public class PileValidator(
    /** The limits in force. */
    public val limits: PileLimits = PileLimits.Default,
) {
    /** Checks the name of a collection that an application may use. */
    public fun collectionName(name: String) {
        if (!isName(name)) {
            throw LakePileException.InvalidArgument("'${printable(name)}' is not a valid collection name.", NAME_HINT)
        }
    }

    /**
     * Checks the name of a collection that belongs to LakePile itself: `_` and then a name.
     * Applications cannot reach such a collection.
     */
    public fun systemCollectionName(name: String) {
        if (name.length > LONGEST_NAME || !name.startsWith('_') || !isName(name.substring(1))) {
            throw LakePileException.InvalidArgument(
                "'${printable(name)}' is not a valid name for a collection of LakePile's own.",
                "Such a name is '_' followed by letters, digits, '_', '.' and '-'.",
            )
        }
    }

    /**
     * Checks the name of a lake. It follows the rules of a collection name, and it must not be a
     * device name of Windows (`CON`, `NUL`, `COM1`, …, with or without an extension), because a
     * lake's name becomes the name of a directory on every system.
     */
    public fun lakeName(name: String) {
        if (!isName(name)) {
            throw LakePileException.InvalidArgument("'${printable(name)}' is not a valid lake name.", NAME_HINT)
        }
        if (name.substringBefore('.').uppercase() in WINDOWS_DEVICE_NAMES) {
            throw LakePileException.InvalidArgument(
                "'${printable(name)}' cannot be a lake name: Windows keeps that name for a device.",
                "Choose another name. A lake's name becomes a directory name, and has to work on every system.",
            )
        }
    }

    /** Checks the id of a record: not empty, valid as UTF-8, and within [PileLimits.idBytes]. */
    public fun recordId(id: String) {
        val bytes = utf8Length(id)
        if (id.isEmpty() || bytes < 0) {
            throw LakePileException.InvalidArgument(
                if (id.isEmpty()) "A record id cannot be empty." else "A record id is not valid text: it holds half of a surrogate pair.",
                "Leave the id out to let the lake make one.",
            )
        }
        if (bytes > limits.idBytes) {
            throw LakePileException.LimitExceeded(
                "A record id is $bytes bytes long; the limit is ${limits.idBytes} bytes.",
                "Use a shorter id, or leave it out to let the lake make one.",
            )
        }
    }

    /**
     * Checks the content of a record of [collection]: nesting depth, field names, text, and the
     * size as JSON. [id] is the record's id when it has one already, and is used in messages only.
     */
    public fun content(
        collection: String,
        id: String?,
        data: PileValue.Object,
    ) {
        val what = if (id == null) "A new record for collection '$collection'" else "Record '${printable(id)}' in collection '$collection'"
        if (nestingDepth(data) > limits.nestingDepth) {
            throw LakePileException.LimitExceeded(
                "$what is nested more than ${limits.nestingDepth} levels deep.",
                "Flatten the structure, or raise the limit where the lake is opened: limits = PileLimits(nestingDepth = …).",
            )
        }
        // The size comes first: it bounds what is left to look at. A value made in code can hold one part many times, so it is
        // small in memory and as large as you like as JSON. It is measured no further than the largest record there can be.
        val sink = CountingJsonSink(most = PileLimits.MAX_RECORD_BYTES.toLong())
        writeJson(data, sink, plain = false)
        if (sink.bytes > limits.recordBytes) {
            val size = if (sink.isFull) "more than ${PileLimits.MAX_RECORD_BYTES}" else "${sink.bytes}"
            throw LakePileException.LimitExceeded(
                "$what is $size bytes as JSON; the limit is ${limits.recordBytes} bytes.",
                "Keep large content somewhere else and store a reference to it, " +
                    "or raise the limit where the lake is opened: limits = PileLimits(recordBytes = …).",
            )
        }
        checkText(what, data)
    }

    private fun checkText(
        what: String,
        value: PileValue,
    ) {
        when (value) {
            is PileValue.Text -> {
                if (utf8Length(value.value) < 0) {
                    throw LakePileException.InvalidArgument("$what has text that is not valid: it holds half of a surrogate pair.")
                }
            }

            is PileValue.List -> {
                for (item in value.items) checkText(what, item)
            }

            is PileValue.Object -> {
                for ((key, item) in value.fields) {
                    val bytes = utf8Length(key)
                    if (bytes < 0) {
                        throw LakePileException.InvalidArgument(
                            "$what has a field name that is not valid text: it holds half of a surrogate pair.",
                        )
                    }
                    if (bytes > limits.keyBytes) {
                        throw LakePileException.LimitExceeded(
                            "$what has a field name of $bytes bytes; the limit is ${limits.keyBytes} bytes.",
                            "Use a shorter field name, or raise the limit where the lake is opened: limits = PileLimits(keyBytes = …).",
                        )
                    }
                    checkText(what, item)
                }
            }

            else -> {}
        }
    }

    /** Checks the number of changes in one atomic batch against [PileLimits.batchOperations]. */
    public fun batchSize(operations: Int) {
        if (operations > limits.batchOperations) {
            throw LakePileException.LimitExceeded(
                "A batch has $operations changes; the limit is ${limits.batchOperations}.",
                "Split the work into several batches. Each of them is atomic on its own.",
            )
        }
    }

    /**
     * Checks a change that arrives complete, with its version: the name, the id, the content, and
     * that its `updatedAt` is the time in its version, to the millisecond.
     */
    public fun operation(operation: PileOperation) {
        collectionName(operation.collection)
        recordId(operation.id)
        if (operation.updatedAt.toEpochMilliseconds() != operation.version.milliseconds) {
            throw LakePileException.InvalidArgument(
                "The updatedAt of record '${printable(operation.id)}' in collection '${operation.collection}' " +
                    "is not the time of its version.",
                "A change carries the time in its version stamp as its updatedAt, to the millisecond.",
            )
        }
        if (operation is PileOperation.Put) content(operation.collection, operation.id, operation.data)
    }

    /**
     * Checks a `createdAt` that comes from outside, for a record of [collection]: it lies in the
     * years a time can have, and, cut to whole milliseconds, it is not further ahead of
     * [wallMilliseconds], the wall clock of the lake, than [PileLimits.aheadOfClock]. There is
     * no bound on how old it may be. [id] is the record's id when it has one already.
     * [fromAnotherCopy] says that the time arrives in a change from another copy of the lake,
     * which only changes the hint.
     */
    public fun createdAt(
        collection: String,
        id: String?,
        createdAt: Instant,
        wallMilliseconds: Long,
        fromAnotherCopy: Boolean = false,
    ) {
        val given = truncateToMilliseconds(createdAt).toEpochMilliseconds()
        if (given - limits.aheadOfClock.inWholeMilliseconds <= wallMilliseconds) return
        val what = if (id == null) "a new record for collection '$collection'" else "record '${printable(id)}' in collection '$collection'"
        throw LakePileException.InvalidArgument(
            "The createdAt of $what is more than ${limits.aheadOfClock} ahead of this lake's clock.",
            if (fromAnotherCopy) {
                "Check the clock of the machine the change comes from. To restore data that a wrong clock stamped, " +
                    "pass acceptVersionsFromTheFuture = true."
            } else {
                "Data cannot have been made in the future. Check the clock of the device, or leave createdAt out to let the lake set it."
            },
        )
    }

    private fun isName(name: String): Boolean = isCollectionName(name)
}
