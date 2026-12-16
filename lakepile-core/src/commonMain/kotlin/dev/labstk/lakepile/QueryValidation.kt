@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile

/** The most diagnostics one check gives back, so that a query cannot make the answer large. */
internal const val MAX_DIAGNOSTICS = 100

/**
 * Among how many of the parameters that were given a near name is looked for, for one that was
 * not given: the first of them, in the order they were given. It bounds the work of one
 * diagnostic whatever number of parameters a caller hands over.
 */
internal const val MAX_NAMES_COMPARED = 100

private const val MISPLACED_AGGREGATE_HINT =
    "An aggregate is written directly after summarize: summarize total = count(). Use its column in the stages that follow."

private const val PERCENTILES_HINT = "DamQL has no percentiles and no median. It has count, sum, avg, min, max and countDistinct."

/** Functions that other query languages have and DamQL does not, by their names in lower case, each with what to write. */
private val FUNCTIONS_OF_OTHER_LANGUAGES =
    mapOf(
        "coalesce" to "DamQL has no coalesce. Write if(a != null, a, b) for the first of two values that is not null.",
        "integerdivide" to "DamQL has no integerDivide. Write floor(a / b) to divide and drop what is left over.",
        "median" to PERCENTILES_HINT,
        "percentile" to PERCENTILES_HINT,
        "shift" to
            "DamQL has no shift. Add or subtract a length of time: _createdAt + 7d. " +
            "Moving a date by months or years is left to the application.",
    )

/** The function that asks whether a field is there. */
private const val FUNCTION_OF_A_FIELD = "exists"

/** How many of the columns of a stage the hint for an unknown one lists. */
private const val MAX_COLUMNS_LISTED = 10

/** The function whose second argument is a unit: the length of its windows, written as a duration. */
private const val FUNCTION_WITH_A_UNIT = "bucket"

/** The time zone that every lake knows. */
private const val UTC = "UTC"

/** How a text starts that gives a time zone as an offset: `+02:00`, `UTC+2`, `GMT-5`. */
private val STARTS_OF_AN_OFFSET = listOf("+", "-", "UTC+", "UTC-", "GMT+", "GMT-")

/**
 * The longest text that can be an abbreviation of a time zone. One changed letter makes another
 * zone of it, hours away: `EST` and `EET`.
 */
private const val LONGEST_ABBREVIATION = 4

/** The time zone that [text] was most likely meant to be. A text as short as an abbreviation has to be a name but for its letter case. */
private fun nearestTimeZone(
    text: String,
    names: Collection<String>,
): String? =
    if (text.length <= LONGEST_ABBREVIATION) {
        if (text.equals(UTC, ignoreCase = true)) UTC else names.firstOrNull { it.equals(text, ignoreCase = true) }
    } else {
        nearest(text, listOf(UTC)) ?: nearest(text, names)
    }

/** Whether [text] looks like the abbreviation of a time zone: three or four capital letters. */
private fun isAbbreviation(text: String): Boolean = text.length in 3..LONGEST_ABBREVIATION && text.all { it in 'A'..'Z' }

/** The milliseconds of a second, a minute and an hour: the units that `bucket` takes several of. */
private const val MILLISECONDS_OF_A_SECOND = 1_000L
private const val MILLISECONDS_OF_A_MINUTE = 60_000L
private const val MILLISECONDS_OF_AN_HOUR = 3_600_000L

/**
 * Where in a query a finding points. A query that was read from text turns it into a position
 * in that text.
 *
 * A stage has slots, counted from 0: the condition of a `where`; the columns of an `extend`, a
 * `project` or a `distinct`; the keys of a `sort`; the aggregates of a `summarize` and then its
 * group columns. A path leads from the expression of a slot down to one inside it, by the
 * number of the argument at each step. For an aggregate the empty path is the aggregate itself.
 */
internal sealed interface QueryAnchor {
    data object Source : QueryAnchor

    /** The time zone that the `set` line of a query gives. */
    data object TimeZone : QueryAnchor

    data class StageAt(
        val stage: Int,
    ) : QueryAnchor

    data class Column(
        val stage: Int,
        val slot: Int,
    ) : QueryAnchor

    data class Node(
        val stage: Int,
        val slot: Int,
        val path: List<Int>,
    ) : QueryAnchor
}

/** A fault that a check found, before it is worded for where the query came from. */
internal class Finding(
    val code: String,
    /** What is wrong, as the start of a sentence, with no full stop. */
    val what: String,
    val hint: String?,
    val anchor: QueryAnchor?,
    /** The word of the stage the fault is in (`where`), or `null` when it is in no stage. */
    val stageWord: String?,
    /** The number of that stage, counted from 1. */
    val stageNumber: Int,
)

/** The sentence of a [Finding], with [position] where the query came from text. */
internal fun Finding.message(position: String?): String {
    val stage = if (stageWord == null) "" else " in the $stageWord stage"
    val place =
        when {
            position != null -> ", $position"
            stageWord != null -> " (stage $stageNumber)"
            else -> ""
        }
    return "$what$stage$place."
}

/** The word a stage is written with. */
internal fun stageWord(stage: Stage): String =
    when (stage) {
        is Stage.Where -> "where"
        is Stage.Extend -> "extend"
        is Stage.Project -> "project"
        is Stage.Summarize -> "summarize"
        is Stage.Sort -> "sort"
        is Stage.Limit -> "limit"
        is Stage.Distinct -> "distinct"
    }

/**
 * The name a column gets when it was given none, or `null` when none can be made: a field is
 * named by the last name of its path (with `_` and each index that follows it), a function by
 * its own name and the names of the fields among its arguments.
 */
internal fun derivedName(expr: Expr): String? =
    when (expr) {
        is Expr.Field -> fieldName(expr)
        is Expr.Call -> if (QueryOperators.argumentCounts(expr.name) == null) callName(expr.name, expr.arguments) else null
        else -> null
    }

/** The name of the column of an aggregate: the one it was given, or the one made from it. */
internal fun derivedName(aggregate: Aggregate): String = aggregate.name ?: callName(aggregate.function, aggregate.arguments)

private fun fieldName(field: Expr.Field): String {
    val path = field.path
    val lastName = path.indexOfLast { it is PathStep.Name }
    val name = StringBuilder((path[lastName] as PathStep.Name).name)
    for (index in lastName + 1 until path.size) name.append('_').append((path[index] as PathStep.Index).index)
    return name.toString()
}

private fun callName(
    function: String,
    arguments: List<Expr>,
): String {
    val name = StringBuilder(function)
    for (argument in arguments) {
        if (argument is Expr.Field) name.append('_').append(fieldName(argument))
    }
    return name.toString()
}

/**
 * Checks a query, or one condition, and collects what is wrong with it.
 *
 * It stops at [MAX_DIAGNOSTICS] findings: nothing of the query is looked at after that, so the
 * work of a check is bounded by the query and by that number, and not by how much is wrong.
 */
internal class QueryChecker(
    private val parameterNames: Set<String>?,
    private val limits: QueryLimits,
    private val run: RunChecks?,
    /** Whether the query was built in Kotlin: a hint then says what to write there, and not in text. */
    private val builtInKotlin: Boolean = false,
) {
    /** A checker of the language alone, without what a lake checks before it runs a query. */
    constructor(parameterNames: Set<String>?, limits: QueryLimits) : this(parameterNames, limits, null)

    val findings = ArrayList<Finding>()

    /** The parameters that were met. */
    private val parametersUsed = HashSet<String>()

    private val path = ArrayList<Int>()
    private var stage = 0
    private var stageWord: String? = null
    private var slot = 0

    /**
     * The columns the rows have that come into the stage, when the stages before it name them all;
     * `null` while the rows are still records, which can have any field.
     */
    private var columns: LinkedHashSet<String>? = null

    fun query(
        query: Query,
        recordsOnly: Boolean,
    ) {
        if (query.stages.size > limits.stages) {
            add(
                "too_many_stages",
                "The query has more than ${limits.stages} stages",
                "Do the work in fewer stages. The limit is stages, at most ${QueryLimits.MAX_STAGES}.",
                QueryAnchor.StageAt(limits.stages),
                inStage = false,
            )
        }
        val from = query.from
        if (from != null && !isCollectionName(from)) {
            add(
                "invalid_collection_name",
                "'${printable(from)}' is not a valid collection name",
                NAME_HINT,
                QueryAnchor.Source,
                inStage = false,
            )
        }
        if (run != null) sourceAndSetting(query, run)
        var recordsKept = true
        for ((index, each) in query.stages.withIndex()) {
            // What lies beyond the limit is reported above and not looked at.
            if (index >= limits.stages || isFull()) break
            stage = index
            stageWord = stageWord(each)
            if (recordsOnly && recordsKept && !(each is Stage.Where || each is Stage.Sort || each is Stage.Limit)) {
                recordsKept = false
                add(
                    "not_record_preserving",
                    "Records are not kept",
                    "Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.",
                    QueryAnchor.StageAt(index),
                )
            }
            stage(each)
        }
    }

    /**
     * Checks one condition on its own, as a `where` would hold it, in no stage. One that a lake is
     * to delete by uses every parameter it was given.
     */
    fun condition(expr: Expr) {
        stage = 0
        stageWord = null
        if (run != null) timeZone(inText = null, run)
        expression(expr, 0)
        if (run != null) unusedParameters()
    }

    /**
     * The parameters that were given and not met, when nothing else is wrong: what is wrong
     * otherwise can be why one was not met. A query does not check this (docs/spec/damql.md §8.6).
     */
    private fun unusedParameters() {
        if (parameterNames == null || findings.isNotEmpty()) return
        for (name in parameterNames) {
            if (isFull()) return
            if (name in parametersUsed) continue
            add(
                "unused_parameter",
                "The parameter '${printable(name)}' was given, and the condition does not use it",
                "Write ${if (builtInKotlin) "param(\"${printable(name)}\")" else ":${printable(name)}"} where its value belongs, " +
                    "or leave the parameter out.",
                anchor = null,
                inStage = false,
            )
        }
    }

    /** What a lake checks about the source and the setting of a query that it is to run. */
    private fun sourceAndSetting(
        query: Query,
        run: RunChecks,
    ) {
        val from = query.from
        val handedTo = run.collection
        if (handedTo == null && from == null) {
            add(
                "missing_source",
                "The query names no collection",
                "Start it with from and a collection: from workouts | where …. Or hand it to a collection: collection.find(…).",
                anchor = null,
                inStage = false,
            )
        }
        if (handedTo != null && from != null && from != handedTo) {
            add(
                "wrong_source",
                "The query reads '${printable(from)}', and it was handed to the collection '${printable(handedTo)}'",
                "Leave from out: a collection is the source of every query that is handed to it. To read another collection, ask the lake.",
                QueryAnchor.Source,
                inStage = false,
            )
        }
        timeZone(query.timeZone, run)
    }

    /**
     * What a lake checks about the time zone: [inText] is the one the query sets, and [run] has
     * the one that was handed over next to it. There is one of them at most, and the lake knows it.
     */
    private fun timeZone(
        inText: String?,
        run: RunChecks,
    ) {
        val handedOver = run.timeZone
        if (inText != null && handedOver != null && inText != handedOver) {
            add(
                "conflicting_time_zone",
                "The query sets the time zone '${printable(inText)}', and it was handed over with '${printable(handedOver)}'",
                "Name the time zone once: leave out the set line, or the time zone next to the text.",
                QueryAnchor.TimeZone,
                inStage = false,
            )
            return
        }
        val timeZone = inText ?: handedOver
        val known = run.timeZoneNames
        if (timeZone != null && timeZone != UTC && known != null) {
            val names = known()
            if (timeZone !in names) {
                val nearest = nearestTimeZone(timeZone, names)
                val hint =
                    when {
                        nearest != null -> {
                            "Did you mean '$nearest'?"
                        }

                        STARTS_OF_AN_OFFSET.any { timeZone.startsWith(it) } -> {
                            "An offset is no time zone of a query: it knows of no summer time. Name the zone: Europe/Warsaw."
                        }

                        isAbbreviation(timeZone) -> {
                            "An abbreviation is no time zone here: several zones can share one, and it says nothing of summer time. " +
                                "Name the zone: America/New_York."
                        }

                        else -> {
                            "A time zone is UTC or a name of the time zone database, written exactly: Europe/Warsaw."
                        }
                    }
                add("unknown_time_zone", "Unknown time zone '${printable(timeZone)}'", hint, QueryAnchor.TimeZone, inStage = false)
            }
        }
    }

    /** Checks one stage, slot by slot: of each column its name, then its expression. */
    private fun stage(stage: Stage) {
        when (stage) {
            is Stage.Where -> {
                expression(stage.condition, 0)
            }

            // Each column of an extend is there for the ones behind it.
            is Stage.Extend -> {
                columns(stage.columns, 0, HashSet(), namedAfterItsExpression = false) { columns?.add(it) }
            }

            is Stage.Project -> {
                val named = LinkedHashSet<String>()
                columns(stage.columns, 0, HashSet()) { named.add(it) }
                columns = named
            }

            is Stage.Distinct -> {
                val named = LinkedHashSet<String>()
                columns(stage.columns, 0, HashSet()) { named.add(it) }
                columns = named
            }

            is Stage.Summarize -> {
                val seen = HashSet<String>()
                for ((index, aggregate) in stage.aggregates.withIndex()) {
                    if (isFull()) return
                    name(derivedName(aggregate), index, seen)
                    aggregate(aggregate, index)
                }
                val named = LinkedHashSet<String>()
                columns(stage.by, stage.aggregates.size, seen) { named.add(it) }
                // In the order of the result: the group columns come first.
                stage.aggregates.mapTo(named, ::derivedName)
                columns = named
            }

            is Stage.Sort -> {
                for ((index, key) in stage.keys.withIndex()) {
                    if (isFull()) return
                    expression(key.expr, index)
                }
            }

            is Stage.Limit -> {}
        }
    }

    /**
     * The columns of a stage, in the slots from [firstSlot] on. [seen] holds the names of the
     * columns of the stage that stand in front of them. [given] is told the name of each column
     * once its expression was looked at.
     */
    private fun columns(
        columns: List<Named>,
        firstSlot: Int,
        seen: MutableSet<String>,
        namedAfterItsExpression: Boolean = true,
        given: (String) -> Unit,
    ) {
        for ((index, column) in columns.withIndex()) {
            if (isFull()) return
            val name = column.name ?: if (namedAfterItsExpression) derivedName(column.expr) else null
            name(name, firstSlot + index, seen)
            expression(column.expr, firstSlot + index)
            if (name != null) given(name)
        }
    }

    /** The name of the column in [slot]: it has one, and no column in front of it has the same. */
    private fun name(
        name: String?,
        slot: Int,
        seen: MutableSet<String>,
    ) {
        if (name == null) {
            add(
                "unnamed_column",
                "Unnamed column",
                "Its name cannot be made from its expression. Write a name in front of it: total = a + b.",
                QueryAnchor.Column(stage, slot),
            )
        } else if (!seen.add(name)) {
            add(
                "duplicate_column",
                "Two columns are named '${printable(name)}'",
                "Give one of them another name: total = sum(a).",
                QueryAnchor.Column(stage, slot),
            )
        }
    }

    private fun aggregate(
        aggregate: Aggregate,
        slot: Int,
    ) {
        if (isFull()) return
        this.slot = slot
        path.clear()
        if (aggregate.depth > limits.nestingDepth) {
            tooDeep()
            return
        }
        val name = aggregate.function
        val signature = QueryFunctions.find(name)
        when {
            signature == null -> {
                unknownFunction(name)
            }

            !signature.aggregate -> {
                add(
                    "not_an_aggregate",
                    "The function '$name' is not an aggregate but is used as one",
                    "summarize takes aggregates such as count(), sum(x) and max(x). Compute other values in an extend stage.",
                    node(),
                )
            }

            aggregate.arguments.size !in signature.arguments -> {
                wrongArgumentCount(signature, aggregate.arguments.size)
            }
        }
        if (signature?.aggregate == true) textsForFields(name, aggregate.arguments)
        walkArguments(aggregate.arguments)
    }

    /**
     * A text that stands alone as an argument of an aggregate or of `exists` is a slip: it is the
     * same for every row, and a field was meant.
     */
    private fun textsForFields(
        function: String,
        arguments: List<Expr>,
    ) {
        for ((index, argument) in arguments.withIndex()) {
            if (argument !is Expr.Literal || argument.value !is PileValue.Text) continue
            path.add(index)
            add(
                "text_for_a_field",
                "The argument of '$function' is a text and not a field",
                if (builtInKotlin) {
                    "Write the field as field(…): $function(field(\"minutes\"))."
                } else {
                    "Write the field without quotes: $function(minutes)."
                },
                node(),
            )
            path.removeAt(path.lastIndex)
        }
    }

    /** A field whose name no column has that the stage before gives. What lies below a column is not known. */
    private fun knownColumn(field: Expr.Field) {
        val known = columns ?: return
        val name = (field.path[0] as PathStep.Name).name
        if (name in known) return
        // Among the first columns only, so that the work of one diagnostic does not grow with their number.
        val nearest = nearest(name, known.take(MAX_NAMES_COMPARED))
        val hint =
            if (nearest != null) {
                "Did you mean '${printable(nearest)}'?"
            } else {
                val more = known.size - MAX_COLUMNS_LISTED
                "The stage before it gives these columns: " + known.take(MAX_COLUMNS_LISTED).joinToString { printable(it) } +
                    if (more > 0) " and $more more." else "."
            }
        add("unknown_column", "Unknown column '${printable(name)}'", hint, node())
    }

    private fun expression(
        expr: Expr,
        slot: Int,
    ) {
        if (isFull()) return
        this.slot = slot
        path.clear()
        if (depthOf(expr) > limits.nestingDepth) {
            tooDeep()
            return
        }
        walk(expr)
    }

    private fun walk(expr: Expr) {
        when (expr) {
            is Expr.Param -> {
                parametersUsed += expr.name
                if (parameterNames != null && expr.name !in parameterNames) unknownParameter(expr.name, parameterNames)
            }

            is Expr.Call -> {
                if (QueryOperators.argumentCounts(expr.name) == null) function(expr.name, expr.arguments.size)
                val hasAUnit = expr.name == FUNCTION_WITH_A_UNIT && expr.arguments.size == 2
                if (hasAUnit) unit(expr.arguments[1])
                if (expr.name == FUNCTION_OF_A_FIELD) textsForFields(expr.name, expr.arguments)
                walkArguments(expr.arguments, unitAt = if (hasAUnit) 1 else -1)
            }

            is Expr.Duration -> {
                if (expr.unit == Expr.Duration.Unit.Months || expr.unit == Expr.Duration.Unit.Years) {
                    add(
                        "misplaced_duration",
                        "A duration in months or years is no number",
                        "Months and years have no fixed length. They are units of bucket: bucket(_createdAt, 1mo). " +
                            "Write a length of time in days: 30d.",
                        node(),
                    )
                }
            }

            is Expr.Field -> {
                knownColumn(expr)
            }

            else -> {}
        }
    }

    /**
     * The unit of `bucket` (docs/spec/damql.md §6.2): a duration, of any amount from 1 in
     * seconds, minutes and hours, and of the amount 1 in days, weeks, months and years.
     */
    private fun unit(unit: Expr) {
        path.add(1)
        val fault =
            when {
                unit !is Expr.Duration -> {
                    "The unit of bucket is not a duration" to
                        "Write the length of the windows as a duration: bucket(_createdAt, 1d). " +
                        "It cannot come from a number, a field or a parameter."
                }

                unit.amount == 0L -> {
                    "The unit of bucket is zero" to "A window has a length: bucket(_createdAt, 1h)."
                }

                else -> {
                    val milliseconds =
                        when (unit.unit) {
                            Expr.Duration.Unit.Seconds -> MILLISECONDS_OF_A_SECOND
                            Expr.Duration.Unit.Minutes -> MILLISECONDS_OF_A_MINUTE
                            Expr.Duration.Unit.Hours -> MILLISECONDS_OF_AN_HOUR
                            else -> null
                        }
                    when {
                        milliseconds == null && unit.amount != 1L -> {
                            "bucket takes one day, week, month or year at a time" to
                                "Write 1d, 1w, 1mo or 1y. Seconds, minutes and hours can be several: bucket(_createdAt, 6h)."
                        }

                        milliseconds != null && unit.amount > Long.MAX_VALUE / milliseconds -> {
                            "The unit of bucket is longer than a whole number of milliseconds can say" to
                                "Write a shorter window: bucket(_createdAt, 1h)."
                        }

                        else -> {
                            null
                        }
                    }
                }
            }
        if (fault != null) add("invalid_unit", fault.first, fault.second, node())
        path.removeAt(path.lastIndex)
    }

    /**
     * Walks [arguments] in order, and none of them once the findings are full. [unitAt] is the
     * argument that is the unit of `bucket`, which [unit] has looked at; -1 for none.
     */
    private fun walkArguments(
        arguments: List<Expr>,
        unitAt: Int = -1,
    ) {
        for ((index, argument) in arguments.withIndex()) {
            if (isFull()) return
            if (index == unitAt) continue
            path.add(index)
            walk(argument)
            path.removeAt(path.lastIndex)
        }
    }

    private fun function(
        name: String,
        argumentCount: Int,
    ) {
        val signature = QueryFunctions.find(name)
        when {
            signature == null -> {
                unknownFunction(name)
            }

            signature.aggregate -> {
                add("misplaced_aggregate", "Misplaced aggregate function '$name'", MISPLACED_AGGREGATE_HINT, node())
            }

            argumentCount !in signature.arguments -> {
                wrongArgumentCount(signature, argumentCount)
            }
        }
    }

    private fun unknownFunction(name: String) {
        val nearest = nearest(name, QueryFunctions.all.map { it.name })
        val hint = FUNCTIONS_OF_OTHER_LANGUAGES[name.lowercase()] ?: nearest?.let { "Did you mean '$it'?" }
        add("unknown_function", "Unknown function '${printable(name)}'", hint, node())
    }

    private fun wrongArgumentCount(
        signature: FunctionSignature,
        argumentCount: Int,
    ) {
        val counts = signature.arguments
        val takes =
            when {
                counts.last == Int.MAX_VALUE -> "${counts.first} or more arguments"
                counts.first != counts.last -> "${counts.first} or ${counts.last} arguments"
                counts.first == 0 -> "no argument"
                counts.first == 1 -> "1 argument"
                else -> "${counts.first} arguments"
            }
        add(
            "wrong_argument_count",
            "Wrong number of arguments for the function '${signature.name}'",
            "'${signature.name}' takes $takes, not $argumentCount.",
            node(),
        )
    }

    private fun unknownParameter(
        name: String,
        given: Set<String>,
    ) {
        // Among the first names only: the work of one diagnostic does not grow with the number of parameters.
        val nearest = nearest(name, given.take(MAX_NAMES_COMPARED))
        add(
            "unknown_parameter",
            "No value was given for the parameter ':${printable(name)}', which is used",
            if (nearest == null) "Give every parameter of the query a value when it runs." else "Did you mean ':${printable(nearest)}'?",
            node(),
        )
    }

    private fun tooDeep() {
        add(
            "query_too_deep",
            "An expression is nested more than ${limits.nestingDepth} levels deep",
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "The limit is nestingDepth, at most ${QueryLimits.MAX_NESTING_DEPTH}.",
            node(),
        )
    }

    private fun node(): QueryAnchor = QueryAnchor.Node(stage, slot, path.toList())

    /** Whether the findings are as many as come back. Nothing more is looked at then. */
    private fun isFull(): Boolean = findings.size >= MAX_DIAGNOSTICS

    private fun add(
        code: String,
        what: String,
        hint: String?,
        anchor: QueryAnchor?,
        inStage: Boolean = true,
    ) {
        if (isFull()) return
        findings.add(Finding(code, what, hint, anchor, if (inStage) stageWord else null, stage + 1))
    }
}

/** Checks [query] as a query that did not come from text: a diagnostic names the stage, and has no position. */
internal fun validateQuery(
    query: Query,
    params: QueryParams?,
    limits: QueryLimits,
    recordsOnly: Boolean,
): List<Diagnostic> {
    val checker = QueryChecker(params?.names, limits, run = null, builtInKotlin = true)
    checker.query(query, recordsOnly)
    return checker.findings.map { Diagnostic(it.code, it.message(position = null), it.hint) }
}

/** What a lake checks, beyond the language, about a query that it is to run. */
@InternalLakePileApi
public class RunChecks(
    /** The collection the query was handed to, or `null` when it was handed to the lake. */
    public val collection: String? = null,
    /**
     * The time zone that was handed over next to the query or the condition, or `null` when none
     * was. It is the zone of a query that sets none, and has to be the one of a query that does.
     */
    public val timeZone: String? = null,
    /**
     * The time zones the lake knows besides `UTC`, in the order in which a near name is looked
     * for; or `null` when the time zone of a query is not checked.
     */
    public val timeZoneNames: (() -> Collection<String>)? = null,
)

/**
 * A query that was checked for a lake to run: the query, what is wrong with it, and the means
 * to say where in it something stands. A condition is the query with that one `where` stage.
 */
@InternalLakePileApi
public class QueryToRun internal constructor(
    /** The query, or `null` when the text could not be read as one. */
    public val query: Query?,
    /** What is wrong with it. A query with an error among these is not run. */
    public val diagnostics: List<Diagnostic>,
    private val isCondition: Boolean,
    private val describe: (Finding) -> Diagnostic,
) {
    /**
     * A diagnostic about the expression that [path] leads to, below the column or key [slot] of
     * the stage [stage], worded and placed like the diagnostics of the checks.
     */
    public fun diagnostic(
        code: String,
        what: String,
        hint: String?,
        severity: Diagnostic.Severity,
        stage: Int,
        slot: Int,
        path: List<Int>,
    ): Diagnostic {
        val word = if (isCondition) null else query?.stages?.getOrNull(stage)?.let(::stageWord)
        return describe(Finding(code, what, hint, QueryAnchor.Node(stage, slot, path), word, stage + 1)).copy(severity = severity)
    }
}

/**
 * [query] with the time zone that was handed over next to it, when there is one and the query
 * has passed its checks: they refuse a zone that no query could hold.
 */
internal fun inItsTimeZone(
    query: Query,
    run: RunChecks,
    findings: List<Finding>,
): Query = if (run.timeZone == null || findings.isNotEmpty()) query else Query(query.from, query.stages, run.timeZone)

/** Checks a query that was built in Kotlin, as a lake does before it runs one. */
@InternalLakePileApi
public fun checkQueryToRun(
    query: Query,
    params: QueryParams,
    limits: QueryLimits,
    recordsOnly: Boolean,
    run: RunChecks,
): QueryToRun {
    val checker = QueryChecker(params.names, limits, run, builtInKotlin = true)
    checker.query(query, recordsOnly)
    val describe = { finding: Finding -> Diagnostic(finding.code, finding.message(position = null), finding.hint) }
    return QueryToRun(inItsTimeZone(query, run, checker.findings), checker.findings.map(describe), isCondition = false, describe)
}

/** Checks a condition that was built in Kotlin, as a lake does before it deletes by one. */
@InternalLakePileApi
public fun checkConditionToRun(
    condition: Expr,
    params: QueryParams,
    limits: QueryLimits,
    run: RunChecks = RunChecks(),
): QueryToRun {
    val checker = QueryChecker(params.names, limits, run, builtInKotlin = true)
    checker.condition(condition)
    val describe = { finding: Finding -> Diagnostic(finding.code, finding.message(position = null), finding.hint) }
    return conditionToRun(condition, run, checker.findings, checker.findings.map(describe), describe)
}

/** A condition as the query that has it as its one `where` stage. */
internal fun conditionToRun(
    condition: Expr,
    run: RunChecks,
    findings: List<Finding>,
    diagnostics: List<Diagnostic>,
    describe: (Finding) -> Diagnostic,
): QueryToRun =
    QueryToRun(inItsTimeZone(Query(null, listOf(Stage.Where(condition))), run, findings), diagnostics, isCondition = true, describe)

/** The failure of a query that has an error among its [diagnostics]: its message and hint are those of the first error. */
@InternalLakePileApi
public fun failureOf(diagnostics: List<Diagnostic>): LakePileException {
    val first = diagnostics.firstOrNull { it.severity == Diagnostic.Severity.Error } ?: diagnostics.first()
    return if (first.code in CODES_OF_LIMITS) {
        LakePileException.LimitExceeded(first.message, first.hint, diagnostics = diagnostics)
    } else {
        LakePileException.InvalidQuery(first.message, first.hint, diagnostics = diagnostics)
    }
}

private val CODES_OF_LIMITS = setOf("query_too_long", "query_too_deep", "too_many_stages")
