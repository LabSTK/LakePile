package dev.labstk.lakepile

/**
 * The limits on a query. Each has a default that suits most uses and a hard maximum that
 * nothing goes beyond; a value outside 1 to the maximum fails with `invalid_argument`.
 *
 * They are separate from [PileLimits], which bound what is written to a lake.
 */
public data class QueryLimits(
    /** The longest query text, in bytes of UTF-8. Default 64 KiB, at most 1 MiB. */
    val textBytes: Int = 64 * 1024,
    /**
     * How deep an expression can be nested. A chain counts: `a and b and c` is three levels.
     * Default 64, at most 128.
     */
    val nestingDepth: Int = 64,
    /** The most stages in one query. Default 64, at most 256. */
    val stages: Int = 64,
) {
    init {
        check("textBytes", textBytes, MAX_TEXT_BYTES)
        check("nestingDepth", nestingDepth, MAX_NESTING_DEPTH)
        check("stages", stages, MAX_STAGES)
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
        /** The hard maximum of [textBytes]: 1 MiB. */
        public const val MAX_TEXT_BYTES: Int = 1024 * 1024

        /** The hard maximum of [nestingDepth]. No expression can be made that is nested deeper. */
        public const val MAX_NESTING_DEPTH: Int = 128

        /** The hard maximum of [stages]. */
        public const val MAX_STAGES: Int = 256

        /** The limits when none are given. Declared last: it needs the maxima above. */
        public val Default: QueryLimits = QueryLimits()
    }
}
