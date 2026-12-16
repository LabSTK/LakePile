package dev.labstk.lakepile

/**
 * The parameters of a query: values, each under the name the query uses for it (`:name`).
 *
 * A parameter is how a value that is not known when the query is written gets into it. The value
 * is handed over next to the query and is never made part of its text.
 *
 * `toString` gives the names and no value: parameters often hold what a person typed.
 */
public class QueryParams internal constructor(
    private val values: Map<String, PileValue>,
) {
    /** The names of the parameters, in the order they were given. The set cannot be changed. */
    public val names: Set<String> = frozenNames(values)

    /** The value of the parameter [name], or `null` when there is no such parameter. */
    public operator fun get(name: String): PileValue? = values[name]

    /** Whether there is no parameter at all. */
    public fun isEmpty(): Boolean = values.isEmpty()

    /** Two sets of parameters are equal when they have the same names with equal values, in any order. */
    override fun equals(other: Any?): Boolean = other is QueryParams && other.values == values

    /** A hash that agrees with [equals]. */
    override fun hashCode(): Int = values.hashCode()

    /** The names of the parameters. No value is printed. */
    override fun toString(): String = values.keys.joinToString(prefix = "QueryParams(", postfix = ")")

    /** Where the parameters of a query that has none are found. */
    public companion object {
        /** No parameters. */
        public val Empty: QueryParams = QueryParams(emptyMap())
    }
}

/**
 * The parameters of a query, each a name and its value:
 *
 * `queryParamsOf("activity" to "run", "since" to lastWeek)`
 *
 * A name is an identifier, written without the colon. A value is anything [PileValue.of]
 * accepts. A name that is not an identifier, or is given twice, fails with `invalid_query`.
 */
@Throws(LakePileException::class)
public fun queryParamsOf(vararg params: Pair<String, Any?>): QueryParams {
    if (params.isEmpty()) return QueryParams.Empty
    val values = LinkedHashMap<String, PileValue>()
    for ((name, value) in params) {
        checkParameterName(name)
        if (name in values) throw LakePileException.InvalidQuery("The parameter '$name' is given twice.")
        values[name] = PileValue.of(value)
    }
    return QueryParams(values)
}
