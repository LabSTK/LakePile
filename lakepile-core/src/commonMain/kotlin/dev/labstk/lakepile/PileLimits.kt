package dev.labstk.lakepile

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The limits a lake puts on what is written to it. Each has a default that suits most uses and a
 * hard maximum that no lake goes beyond; a value outside 1 to the maximum fails with
 * `invalid_argument`.
 */
public data class PileLimits
    @Throws(LakePileException::class)
    constructor(
        /**
         * The largest content of one record, in bytes of its compact typed JSON
         * ([PileValue.toJson]) as UTF-8. Default 1 MiB, at most 16 MiB.
         */
        val recordBytes: Int = 1024 * 1024,
        /** The longest record id, in bytes of UTF-8. Default 256, at most 1024. */
        val idBytes: Int = 256,
        /**
         * How deep lists and objects can be nested in a record's content. Default 64, at most 127:
         * one level less than any value can have ([PileValue.MAX_NESTING_DEPTH]), so that a row of a
         * query can hold a whole content as a column.
         */
        val nestingDepth: Int = 64,
        /** The longest name of a field, in bytes of UTF-8. Default 1 KiB, at most 4 KiB. */
        val keyBytes: Int = 1024,
        /** The most changes in one atomic batch. Default 100 000, at most 1 000 000. */
        val batchOperations: Int = 100_000,
        /**
         * How far ahead of this lake's clock a time from outside may be: the version of a change from
         * another copy of the lake, and a `createdAt` that a write or such a change gives. Default
         * 5 minutes, at most 24 hours.
         */
        val aheadOfClock: Duration = 5.minutes,
    ) {
        init {
            check("recordBytes", recordBytes, MAX_RECORD_BYTES)
            check("idBytes", idBytes, MAX_ID_BYTES)
            check("nestingDepth", nestingDepth, MAX_NESTING_DEPTH)
            check("keyBytes", keyBytes, MAX_KEY_BYTES)
            check("batchOperations", batchOperations, MAX_BATCH_OPERATIONS)
            if (aheadOfClock < 1.seconds || aheadOfClock > MAX_AHEAD_OF_CLOCK) {
                throw LakePileException.InvalidArgument(
                    "The limit aheadOfClock must be between 1 second and 24 hours.",
                )
            }
        }

        private fun check(
            name: String,
            value: Int,
            maximum: Int,
        ) {
            if (value !in 1..maximum) {
                throw LakePileException.InvalidArgument("The limit $name must be between 1 and $maximum; $value is not.")
            }
        }

        /** The default limits and the hard maxima. */
        public companion object {
            /** The hard maximum of [recordBytes]: 16 MiB. */
            public const val MAX_RECORD_BYTES: Int = 16 * 1024 * 1024

            /** The hard maximum of [idBytes]. */
            public const val MAX_ID_BYTES: Int = 1024

            /** The hard maximum of [nestingDepth]: one level less than a value can have. */
            public const val MAX_NESTING_DEPTH: Int = PileValue.MAX_NESTING_DEPTH - 1

            /** The hard maximum of [keyBytes]: 4 KiB. */
            public const val MAX_KEY_BYTES: Int = 4096

            /** The hard maximum of [batchOperations]. */
            public const val MAX_BATCH_OPERATIONS: Int = 1_000_000

            /** The hard maximum of [aheadOfClock]. */
            public val MAX_AHEAD_OF_CLOCK: Duration = 24.hours

            /** The limits of a lake that was given none. Declared last: it needs the maxima above. */
            public val Default: PileLimits = PileLimits()
        }
    }
