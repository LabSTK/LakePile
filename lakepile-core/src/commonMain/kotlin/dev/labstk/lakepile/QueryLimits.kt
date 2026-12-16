package dev.labstk.lakepile

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The limits on a query: three on how it is written, and four on running it. Each has a default
 * that suits most uses and a hard maximum that nothing goes beyond; a value outside 1 to the
 * maximum fails with `invalid_argument`.
 *
 * A query that goes beyond a limit fails with `limit_exceeded`. It never gives a part of its
 * answer: a result that was cut off could be taken for the whole.
 *
 * They are separate from [PileLimits], which bound what is written to a lake.
 */
public data class QueryLimits
    @Throws(LakePileException::class)
    constructor(
        /** The longest query text, in bytes of UTF-8. Default 64 KiB, at most 1 MiB. */
        val textBytes: Int = 64 * 1024,
        /**
         * How deep an expression can be nested. A chain counts: `a and b and c` is three levels.
         * Default 64, at most 128.
         */
        val nestingDepth: Int = 64,
        /** The most stages in one query. Default 64, at most 256. */
        val stages: Int = 64,
        /** The most rows a query reads from its collection. Default 10 000 000, at most 1 000 000 000 000. */
        val rowsScanned: Long = 10_000_000,
        /** The most rows a query gives, and the most records a `find` gives. Default 10 000, at most 1 000 000. */
        val rowsReturned: Int = 10_000,
        /**
         * The most data a query holds at one time, in bytes: the rows that a `sort` or a `distinct`
         * keeps, the keys that a `sort` has for them, the groups of a `summarize` and the rows of its
         * result, each counted as its compact JSON, and the texts that functions make for the row the
         * query is at. The memory it takes to hold them is several times as much. Default 64 MiB, at
         * most 1 GiB.
         */
        val memoryBytes: Long = 64L * 1024 * 1024,
        /**
         * How long a query may run. The lake looks at its clock by the work a query does, so the
         * limit holds for a query that is slow inside a few rows as for one that reads many. Default
         * 30 seconds, at most 1 hour, and at least 1 millisecond.
         */
        val runTime: Duration = 30.seconds,
    ) {
        init {
            check("textBytes", textBytes.toLong(), MAX_TEXT_BYTES.toLong())
            check("nestingDepth", nestingDepth.toLong(), MAX_NESTING_DEPTH.toLong())
            check("stages", stages.toLong(), MAX_STAGES.toLong())
            check("rowsScanned", rowsScanned, MAX_ROWS_SCANNED)
            check("rowsReturned", rowsReturned.toLong(), MAX_ROWS_RETURNED.toLong())
            check("memoryBytes", memoryBytes, MAX_MEMORY_BYTES)
            if (runTime < 1.milliseconds || runTime > MAX_RUN_TIME) {
                throw LakePileException.InvalidArgument("The limit runTime must be between 1 millisecond and 1 hour.")
            }
        }

        private fun check(
            name: String,
            value: Long,
            maximum: Long,
        ) {
            if (value !in 1..maximum) {
                throw LakePileException.InvalidArgument("The limit $name must be between 1 and $maximum; $value is not.")
            }
        }

        /** The default limits and the hard maxima. */
        public companion object {
            /** The hard maximum of [textBytes]: 1 MiB. */
            public const val MAX_TEXT_BYTES: Int = 1024 * 1024

            /** The hard maximum of [nestingDepth]. No expression can be made that is nested deeper. */
            public const val MAX_NESTING_DEPTH: Int = 128

            /** The hard maximum of [stages]. */
            public const val MAX_STAGES: Int = 256

            /** The hard maximum of [rowsScanned]. */
            public const val MAX_ROWS_SCANNED: Long = 1_000_000_000_000

            /** The hard maximum of [rowsReturned]. */
            public const val MAX_ROWS_RETURNED: Int = 1_000_000

            /** The hard maximum of [memoryBytes]: 1 GiB. */
            public const val MAX_MEMORY_BYTES: Long = 1024L * 1024 * 1024

            /** The hard maximum of [runTime]. */
            public val MAX_RUN_TIME: Duration = 1.hours

            /** The limits when none are given. Declared last: it needs the maxima above. */
            public val Default: QueryLimits = QueryLimits()
        }
    }
