package dev.labstk.lakepile

/**
 * An expression of a query: what gives a value for each row. A condition of `where`, a column of
 * `project` and an argument of a function are all expressions.
 *
 * An expression can always be written as DamQL text. One that could not be cannot be made: the
 * constructors fail with `invalid_query`, and with `limit_exceeded` for an expression nested
 * more than [QueryLimits.MAX_NESTING_DEPTH] levels deep.
 */
public sealed interface Expr {
    /**
     * A value written into the query: `"run"`, `5`, `[1, 2]`.
     *
     * The value is a scalar (null, a Boolean, a number, a text, a time) or a list of scalars and
     * lists. An object cannot be written as a literal: it is passed as a parameter.
     */
    public data class Literal
        @Throws(LakePileException::class)
        constructor(
            /** The value. */
            val value: PileValue,
        ) : Expr {
            internal val depth: Int = 1 + nestingDepth(value)

            init {
                checkLiteral(value)
                checkDepth(depth)
            }

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /**
     * A field of the row, by its path: `activity`, `route.name`, `tags[0]`.
     *
     * A path starts with a name. In a row that comes from a record, `_id`, `_createdAt`,
     * `_ingestedAt`, `_updatedAt` and `_data` are the record's own; every other name is a field
     * of its content.
     */
    public class Field
        @Throws(LakePileException::class)
        constructor(
            path: List<PathStep>,
        ) : Expr {
            /** The steps of the path, in order. A copy of what was given, which cannot be changed. */
            public val path: List<PathStep> = frozen(path)

            init {
                checkPath(this.path)
            }

            /** Two fields are equal when they have the same path. */
            override fun equals(other: Any?): Boolean = other is Field && other.path == path

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = path.hashCode()

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /** A parameter: a value that is given by [name] when the query runs. Written `:name`. */
    public data class Param
        @Throws(LakePileException::class)
        constructor(
            /** The name, an identifier. It is written without the colon. */
            val name: String,
        ) : Expr {
            init {
                checkParameterName(name)
            }

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /**
     * An operator or a function with its arguments: `a + 1` is the call `+` with two arguments,
     * `lower(a)` the call `lower` with one.
     *
     * An operator takes exactly its number of arguments. A function name is an identifier, and
     * a function of the language is written in its one spelling (`count`, not `COUNT`). Whether
     * a function exists, and whether it takes this number of arguments, is not checked here:
     * [Query.validate] reports it.
     */
    public class Call
        @Throws(LakePileException::class)
        constructor(
            /** The operator as it is written (`==`, `and`, `contains`), or the name of the function. */
            public val name: String,
            arguments: List<Expr>,
        ) : Expr {
            /** The arguments, in order. A copy of what was given, which cannot be changed. */
            public val arguments: List<Expr> = frozen(arguments)

            internal val depth: Int = 1 + (this.arguments.maxOfOrNull { depthOf(it) } ?: 0)

            init {
                checkCall(name, this.arguments.size)
                checkDepth(depth)
            }

            /** Two calls are equal when they have the same name and equal arguments. */
            override fun equals(other: Any?): Boolean = other is Call && other.name == name && other.arguments == arguments

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = 31 * name.hashCode() + arguments.hashCode()

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /**
     * A length of time with its unit: `90s`, `7d`, `1mo`.
     *
     * It is not a value: it cannot be stored and cannot be a parameter. It keeps its unit, so
     * `7d` is not `1w`; what a unit means depends on where the duration stands.
     */
    public data class Duration
        @Throws(LakePileException::class)
        constructor(
            /** How many of [unit]. Not negative. */
            val amount: Long,
            /** The unit. */
            val unit: Unit,
        ) : Expr {
            init {
                checkDuration(amount)
            }

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)

            /** The units of a duration, with the letters each is written with. */
            public enum class Unit(
                /** How the unit is written in DamQL text. */
                public val symbol: String,
            ) {
                /** Seconds, written `s`. */
                Seconds("s"),

                /** Minutes, written `m`. */
                Minutes("m"),

                /** Hours, written `h`. */
                Hours("h"),

                /** Days, written `d`. */
                Days("d"),

                /** Weeks, written `w`. */
                Weeks("w"),

                /** Months, written `mo`. */
                Months("mo"),

                /** Years, written `y`. */
                Years("y"),
            }
        }

    /**
     * A date and a time of day with no time zone: `@2026-11-22`, `@2026-11-22T10:00:00`.
     *
     * It is not a value. It becomes a point in time when the query runs, in the query's time
     * zone. The date must exist, in the years 0000 to 9999.
     */
    public data class LocalTime
        @Throws(LakePileException::class)
        constructor(
            /** The year, 0 to 9999. */
            val year: Int,
            /** The month, 1 to 12. */
            val month: Int,
            /** The day of the month, from 1. */
            val day: Int,
            /** The hour, 0 to 23. Default 0. */
            val hour: Int = 0,
            /** The minute, 0 to 59. Default 0. */
            val minute: Int = 0,
            /** The second, 0 to 59. Default 0. */
            val second: Int = 0,
            /** The millisecond, 0 to 999. Default 0. */
            val millisecond: Int = 0,
        ) : Expr {
            init {
                checkLocalTime(year, month, day, hour, minute, second, millisecond)
            }

            /** The expression as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }
}

/** One step of the path of a [Expr.Field]: the name of a field, or an index into a list. */
public sealed interface PathStep {
    /** The field named [name] of an object. Any text is a name, the empty one included. */
    public data class Name
        @Throws(LakePileException::class)
        constructor(
            /** The name of the field, exactly as it is stored. */
            val name: String,
        ) : PathStep {
            init {
                checkWritable(name, "A field name")
            }

            /**
             * The name as the text of a query writes it: as it is when it is an identifier, and in
             * backticks otherwise, with a character that could start a new line written as an escape.
             */
            override fun toString(): String = printedName(name)
        }

    /** The item at [index] of a list, counted from 0. */
    public data class Index
        @Throws(LakePileException::class)
        constructor(
            /** The position in the list. Not negative. */
            val index: Int,
        ) : PathStep {
            init {
                checkIndex(index)
            }
        }
}

/** How deep [expr] is nested: 1 for an expression with nothing inside it. */
internal fun depthOf(expr: Expr): Int =
    when (expr) {
        is Expr.Literal -> expr.depth
        is Expr.Call -> expr.depth
        else -> 1
    }
