package dev.labstk.lakepile

/**
 * A query: the collection it reads, and the stages its rows pass through, in order.
 *
 * Build one with `query("workouts") { … }`, or read one from DamQL text. Both give the same
 * `Query`, and two queries are equal when they hold the same.
 *
 * A query can always be written as text. A part that could not be cannot be made: the
 * constructors of the model fail with `invalid_query`. Whether a query makes sense (a function
 * that exists, a parameter that is given) is another matter: [validate] reports that.
 */
public class Query
    @Throws(LakePileException::class)
    constructor(
        /**
         * The collection the query reads, or `null` for a query that is handed to one collection,
         * which is then its source.
         */
        public val from: String?,
        stages: List<Stage>,
        /**
         * The time zone of the query: `"UTC"` or a name of the time zone database, such as
         * `"Europe/Warsaw"`; or `null` for UTC. Default `null`. Any text can stand here: the lake
         * that runs the query refuses a zone it does not know.
         */
        public val timeZone: String? = null,
    ) {
        /** The stages, in order. A copy of what was given, which cannot be changed. */
        public val stages: List<Stage> = frozen(stages)

        init {
            if (from != null) checkWritable(from, "A collection name")
            if (timeZone != null) checkWritable(timeZone, "A time zone")
        }

        /**
         * Whether the query gives back records as they are: its stages are only `where`, `sort` and
         * `limit`. Any other stage gives rows that are no longer records.
         */
        public val isRecordPreserving: Boolean
            get() = stages.all { it is Stage.Where || it is Stage.Sort || it is Stage.Limit }

        /**
         * Checks the query before it runs, and gives what is wrong with it: a function that does not
         * exist or is given the wrong number of arguments, an aggregate outside `summarize`, two
         * columns of one stage with the same name, a source that is no collection name, and more.
         * An empty list means the query can run.
         *
         * [params] are the parameters the query will run with. Default `null`: they are not known,
         * and a parameter that the query uses is not looked for. [limits] bound how deep an
         * expression is nested and how many stages the query has. Default [QueryLimits.Default].
         * [recordsOnly] says that the query is to give back records, which only a query of `where`,
         * `sort` and `limit` stages does. Default `false`.
         *
         * Never fails: every fault is a [Diagnostic]. At most 100 come back.
         */
        public fun validate(
            params: QueryParams? = null,
            limits: QueryLimits = QueryLimits.Default,
            recordsOnly: Boolean = false,
        ): List<Diagnostic> = validateQuery(this, params, limits, recordsOnly)

        /**
         * The query as DamQL text: the one canonical text of this query, which reads back as the
         * same query. This is the form in which a query travels.
         *
         * By default every literal is lifted out of the text into a parameter named `literal1`,
         * `literal2`, …, so that no value of the query is in the text. With [inlineLiterals] the
         * values are written in place: for showing the query to a person, never for sending it.
         * Default `false`.
         */
        public fun toDamql(inlineLiterals: Boolean = false): DamqlText = printQuery(this, inlineLiterals)

        /** Two queries are equal when they have the same source, equal stages and the same time zone. */
        override fun equals(other: Any?): Boolean {
            if (other !is Query) return false
            return other.from == from && other.stages == stages && other.timeZone == timeZone
        }

        /** A hash that agrees with [equals]. */
        override fun hashCode(): Int = 31 * (31 * from.hashCode() + stages.hashCode()) + timeZone.hashCode()

        /**
         * The query as DamQL text, with a parameter name in place of each value: the text of
         * [toDamql]. No value is printed, so a query can be logged.
         */
        override fun toString(): String = toDamql().text

        /** Where the query that asks for everything is found. */
        public companion object {
            /** The query with no source and no stage: handed to a collection, it gives every record. */
            public val All: Query = Query(null, emptyList())
        }
    }

/** One step of a query. Each stage takes the rows of the one before it. */
public sealed interface Stage {
    /** Keeps the rows for which [condition] is true. */
    public data class Where(
        /** The condition. */
        val condition: Expr,
    ) : Stage {
        /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
        override fun toString(): String = printed(this)
    }

    /** Adds columns to each row, or replaces columns of the same name. Every column has a name. */
    public class Extend
        @Throws(LakePileException::class)
        constructor(
            columns: List<Named>,
        ) : Stage {
            /** The columns, in order. A copy of what was given, which cannot be changed. */
            public val columns: List<Named> = frozen(columns)

            init {
                checkNotEmpty(this.columns, "An extend stage needs at least one column.")
                checkAllNamed(this.columns)
            }

            /** Two stages are equal when they are of the same kind with equal columns. */
            override fun equals(other: Any?): Boolean = other is Extend && other.columns == columns

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = columns.hashCode()

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /** Keeps only these columns in each row. */
    public class Project
        @Throws(LakePileException::class)
        constructor(
            columns: List<Named>,
        ) : Stage {
            /** The columns, in order. A copy of what was given, which cannot be changed. */
            public val columns: List<Named> = frozen(columns)

            init {
                checkNotEmpty(this.columns, "A project stage needs at least one column.")
            }

            /** Two stages are equal when they are of the same kind with equal columns. */
            override fun equals(other: Any?): Boolean = other is Project && other.columns == columns

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = columns.hashCode()

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /**
     * Turns the rows into one row for each group, with the [aggregates] computed over the rows
     * of the group. With no [by], all rows are one group.
     */
    public class Summarize
        @Throws(LakePileException::class)
        constructor(
            aggregates: List<Aggregate>,
            by: List<Named> = emptyList(),
        ) : Stage {
            /** The aggregates, in order. A copy of what was given, which cannot be changed. */
            public val aggregates: List<Aggregate> = frozen(aggregates)

            /** The columns that make a group, in order. A copy of what was given, which cannot be changed. */
            public val by: List<Named> = frozen(by)

            init {
                checkNotEmpty(this.aggregates, "A summarize stage needs at least one aggregate.")
            }

            /** Two stages are equal when they are of the same kind with equal aggregates and equal groups. */
            override fun equals(other: Any?): Boolean = other is Summarize && other.aggregates == aggregates && other.by == by

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = 31 * aggregates.hashCode() + by.hashCode()

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /** Puts the rows in the order of the [keys]: by the first key, then by the second where the first is equal, and so on. */
    public class Sort
        @Throws(LakePileException::class)
        constructor(
            keys: List<SortKey>,
        ) : Stage {
            /** The keys, in order. A copy of what was given, which cannot be changed. */
            public val keys: List<SortKey> = frozen(keys)

            init {
                checkNotEmpty(this.keys, "A sort stage needs at least one key.")
            }

            /** Two stages are equal when they are of the same kind with equal keys. */
            override fun equals(other: Any?): Boolean = other is Sort && other.keys == keys

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = keys.hashCode()

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /** Skips [offset] rows, then keeps the next [count]. */
    public data class Limit
        @Throws(LakePileException::class)
        constructor(
            /** How many rows to keep. Not negative. */
            val count: Long,
            /** How many rows to skip first. Not negative. Default 0. */
            val offset: Long = 0,
        ) : Stage {
            init {
                checkLimit(count, offset)
            }

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }

    /** Keeps one row for each different combination of the [columns], with these columns only. */
    public class Distinct
        @Throws(LakePileException::class)
        constructor(
            columns: List<Named>,
        ) : Stage {
            /** The columns, in order. A copy of what was given, which cannot be changed. */
            public val columns: List<Named> = frozen(columns)

            init {
                checkNotEmpty(this.columns, "A distinct stage needs at least one column.")
            }

            /** Two stages are equal when they are of the same kind with equal columns. */
            override fun equals(other: Any?): Boolean = other is Distinct && other.columns == columns

            /** A hash that agrees with [equals]. */
            override fun hashCode(): Int = columns.hashCode()

            /** The stage as DamQL text, with a parameter name in place of each value. No value is printed. */
            override fun toString(): String = printed(this)
        }
}

/**
 * A column of a stage: an expression and, when it was given one, its name.
 *
 * A column without a name gets one from its expression when the query is checked: a field is
 * named by the last name of its path, and a function by its own name and the fields it is given
 * (`sum(minutes)` is `sum_minutes`).
 */
public data class Named
    @Throws(LakePileException::class)
    constructor(
        /** The name of the column, or `null` when it was given none. */
        val name: String?,
        /** What the column holds. */
        val expr: Expr,
    ) {
        init {
            if (name != null) checkWritable(name, "A column name")
        }

        /**
         * The column as DamQL text, with a parameter name in place of each value: `week = bucket(_createdAt, :literal1)`.
         * No value is printed, and the name is written as the text of a query writes it, so that it
         * cannot start a new line.
         */
        override fun toString(): String = printed(this)
    }

/**
 * One aggregate of a `summarize` stage: an aggregate function over the rows of a group.
 *
 * An aggregate is one level above its deepest argument, like a call. One that would be nested
 * more than [QueryLimits.MAX_NESTING_DEPTH] levels deep cannot be made: the constructor fails
 * with `limit_exceeded`.
 */
public class Aggregate
    @Throws(LakePileException::class)
    constructor(
        /** The name of the column, or `null` when it was given none. */
        public val name: String?,
        /** The name of the function, an identifier: `count`, `sum`. */
        public val function: String,
        arguments: List<Expr>,
    ) {
        /** The arguments, in order. A copy of what was given, which cannot be changed. */
        public val arguments: List<Expr> = frozen(arguments)

        internal val depth: Int = 1 + (this.arguments.maxOfOrNull { depthOf(it) } ?: 0)

        init {
            if (name != null) checkWritable(name, "A column name")
            checkFunctionName(function)
            checkDepth(depth)
        }

        /** Two aggregates are equal when they have the same name, the same function and equal arguments. */
        override fun equals(other: Any?): Boolean =
            other is Aggregate && other.name == name && other.function == function && other.arguments == arguments

        /** A hash that agrees with [equals]. */
        override fun hashCode(): Int = 31 * (31 * name.hashCode() + function.hashCode()) + arguments.hashCode()

        /** The aggregate as DamQL text, with a parameter name in place of each value. No value is printed. */
        override fun toString(): String = printed(this)
    }

/** One key of a `sort` stage. */
public data class SortKey(
    /** What to sort by. */
    val expr: Expr,
    /** Whether the smallest or the largest comes first. Default [SortDirection.Ascending]. */
    val direction: SortDirection = SortDirection.Ascending,
    /**
     * Where rows go in which [expr] is null or missing. Default `null`: first when ascending,
     * last when descending.
     */
    val nulls: NullsPosition? = null,
)

/** The direction of a sort key. */
public enum class SortDirection {
    /** The smallest first. Written `asc`. */
    Ascending,

    /** The largest first. Written `desc`. */
    Descending,
}

/** Where a sort puts the rows whose key is null or missing. */
public enum class NullsPosition {
    /** Before every other row. Written `nulls first`. */
    First,

    /** After every other row. Written `nulls last`. */
    Last,
}
