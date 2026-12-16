@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Aggregate
import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.Named
import dev.labstk.lakepile.NullsPosition
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.PileValueOrder
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.SortDirection
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.columnName
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * A query made ready to run: what to ask of storage, and the steps its rows pass through. A
 * plan belongs to one run, because its steps count the rows of that run.
 */
internal class Plan(
    val collection: String,
    val scan: ScanSpec,
    /** The step that reads the collection. */
    val read: ReadStep,
    /** The steps after the reading, in order. */
    val steps: List<Step>,
    /** The names of the columns when the query names them, or `null` when its rows are still records. */
    val columns: List<String>?,
    /** Every comparison of the query, with what the run counts about it. */
    val comparisons: List<Comparison>,
    /** Every aggregate of the query, with what the run counts about it. */
    val aggregates: List<AggregatePlan>,
)

/** A stage of a query together with its place in the query, which what is reported about it names. */
private class Placed(
    val index: Int,
    val stage: Stage,
)

/**
 * Plans [query] on [collection]. With [rewrites] the lake does what answers sooner and changes
 * no row (docs/spec/damql.md §8.5); without, every stage is carried out as it is written. What
 * the plan works out once, for every row, is counted as work of [budget].
 */
internal fun plan(
    query: Query,
    collection: String,
    params: QueryParams,
    now: Instant,
    rewrites: Boolean,
    budget: RunBudget,
): Plan {
    // The checks of a lake refuse a time zone it does not know before anything is planned.
    val calendar = checkNotNull(Calendar.of(query.timeZone)) { "a query with a time zone that is not known is not planned" }
    val compiler = ExprCompiler(params, now, budget, calendar)
    var stages = query.stages.mapIndexed { index, stage -> Placed(index, stage) }
    var scan = ScanSpec(order = ScanOrder.Arrival)
    var hinted = emptyList<String>()
    if (rewrites) {
        val hints = Hints(params, now, budget, calendar)
        for (placed in stages) hints.take((placed.stage as? Stage.Where ?: break).condition)
        scan = scan.copy(ids = hints.ids, createdRange = hints.created, ingestedRange = hints.ingested, fieldRanges = hints.fields)
        hinted = hints.names.toList()
        val sortedByArrival = sortByArrivalAlone(stages)
        if (sortedByArrival != null) {
            if (sortedByArrival.second == SortDirection.Descending) scan = scan.copy(order = ScanOrder.ArrivalReversed)
            stages = stages - sortedByArrival.first
        }
        stages = withLimitsMovedForward(stages)
    }

    val steps = ArrayList<Step>()
    val aggregates = ArrayList<AggregatePlan>()
    var index = 0
    while (index < stages.size) {
        val placed = stages[index]
        val next = stages.getOrNull(index + 1)
        val stage = placed.stage
        if (rewrites && stage is Stage.Sort && next != null && next.stage is Stage.Limit) {
            steps +=
                TopStep(sortKeys(stage, placed.index, compiler), next.stage, damqlOf(stage) + " | " + damqlOf(next.stage), partsOf(stage))
            index += 2
            continue
        }
        steps +=
            when (stage) {
                is Stage.Where -> {
                    WhereStep(compiler.compile(stage.condition, placed.index, 0), damqlOf(stage), partsOf(stage))
                }

                is Stage.Extend -> {
                    ExtendStep(columns(stage.columns, placed.index, compiler), damqlOf(stage), partsOf(stage))
                }

                is Stage.Project -> {
                    ProjectStep(columns(stage.columns, placed.index, compiler), damqlOf(stage), partsOf(stage))
                }

                is Stage.Distinct -> {
                    DistinctStep(columns(stage.columns, placed.index, compiler), damqlOf(stage), partsOf(stage))
                }

                is Stage.Sort -> {
                    SortStep(sortKeys(stage, placed.index, compiler), damqlOf(stage), partsOf(stage))
                }

                is Stage.Limit -> {
                    LimitStep(stage.count, stage.offset, damqlOf(stage))
                }

                is Stage.Summarize -> {
                    val planned = stage.aggregates.mapIndexed { slot, aggregate -> aggregatePlan(aggregate, placed.index, slot, compiler) }
                    aggregates += planned
                    val groups = columns(stage.by, placed.index, compiler, firstSlot = stage.aggregates.size)
                    SummarizeStep(groups, planned, damqlOf(stage), partsOf(stage))
                }
            }
        index++
    }
    val read = ReadStep(damqlOf(Query(collection, emptyList())), readNote(scan.order, hinted))
    return Plan(collection, scan, read, steps, columnsOf(query), compiler.comparisons, aggregates)
}

/**
 * How many parts the expressions of [stage] have: every literal, parameter, field, operator and
 * function. It is what a row that comes into the stage counts for as work, and at least 1.
 */
private fun partsOf(stage: Stage): Long {
    val parts =
        when (stage) {
            is Stage.Where -> partsOf(stage.condition)
            is Stage.Extend -> stage.columns.sumOf { partsOf(it.expr) }
            is Stage.Project -> stage.columns.sumOf { partsOf(it.expr) }
            is Stage.Distinct -> stage.columns.sumOf { partsOf(it.expr) }
            is Stage.Sort -> stage.keys.sumOf { partsOf(it.expr) }
            is Stage.Summarize -> stage.by.sumOf { partsOf(it.expr) } + stage.aggregates.sumOf { 1L + it.arguments.sumOf(::partsOf) }
            is Stage.Limit -> 1L
        }
    return maxOf(parts, 1L)
}

private fun partsOf(expr: Expr): Long = if (expr is Expr.Call) 1L + expr.arguments.sumOf(::partsOf) else 1L

/** One stage as DamQL text, with its literals in place and its parameters by name. */
private fun damqlOf(stage: Stage): String = damqlOf(Query(null, listOf(stage)))

private fun damqlOf(query: Query): String = query.toDamql(inlineLiterals = true).text

private fun readNote(
    order: ScanOrder,
    hinted: List<String>,
): String {
    val direction = if (order == ScanOrder.ArrivalReversed) "from the last arrival back" else "in the order of arrival"
    return when (hinted.size) {
        0 -> direction
        1 -> "$direction; a hint for storage on ${hinted[0]}"
        else -> "$direction; hints for storage on ${hinted.joinToString()}"
    }
}

/** The columns of a stage, ready to run. They stand in the slots of the stage from [firstSlot] on. */
private fun columns(
    columns: List<Named>,
    stage: Int,
    compiler: ExprCompiler,
    firstSlot: Int = 0,
): List<Pair<String, Compiled>> =
    columns.mapIndexed { slot, column ->
        // The checks refuse a column that has no name and none that can be made.
        checkNotNull(columnName(column)) to compiler.compile(column.expr, stage, firstSlot + slot)
    }

private fun aggregatePlan(
    aggregate: Aggregate,
    stage: Int,
    slot: Int,
    compiler: ExprCompiler,
): AggregatePlan =
    AggregatePlan(
        columnName(aggregate),
        aggregate.function,
        aggregate.arguments.mapIndexed { index, argument -> compiler.compile(argument, stage, slot, index) },
        stage,
        slot,
    )

private fun sortKeys(
    stage: Stage.Sort,
    index: Int,
    compiler: ExprCompiler,
): List<SortKeyPlan> =
    stage.keys.mapIndexed { slot, key ->
        val descending = key.direction == SortDirection.Descending
        // Going up, null and missing come first; going down, last; unless the key says where.
        val nullsFirst = key.nulls?.let { it == NullsPosition.First } ?: !descending
        val compiled = compiler.compile(key.expr, index, slot)
        // The value of a field is held by the row it is read from, and one that is the same for every row is held once.
        SortKeyPlan(compiled, descending, nullsFirst, countsAsHeld = key.expr !is Expr.Field && !compiled.constant)
    }

/**
 * The names of the columns of the rows that [query] gives, when it names them: those of its last
 * `project`, `distinct` or `summarize`, and what an `extend` after it adds.
 */
private fun columnsOf(query: Query): List<String>? {
    val naming = query.stages.indexOfLast { it is Stage.Project || it is Stage.Distinct || it is Stage.Summarize }
    if (naming < 0) return null
    val names = LinkedHashSet<String>()
    when (val named = query.stages[naming]) {
        is Stage.Project -> {
            named.columns.forEach { column -> columnName(column)?.let { names += it } }
        }

        is Stage.Distinct -> {
            named.columns.forEach { column -> columnName(column)?.let { names += it } }
        }

        // The group columns first, then the aggregates.
        is Stage.Summarize -> {
            named.by.forEach { column -> columnName(column)?.let { names += it } }
            named.aggregates.forEach { names += columnName(it) }
        }

        else -> {}
    }
    for (later in query.stages.subList(naming + 1, query.stages.size)) {
        if (later is Stage.Extend) later.columns.forEach { column -> column.name?.let { names += it } }
    }
    return names.toList()
}

/**
 * The first `sort` of the query and its direction, when it sorts by `_ingestedAt` alone and
 * only `where` stages stand in front of it: its rows are then the records as they are read, and
 * reading them in that order is the sort.
 */
private fun sortByArrivalAlone(stages: List<Placed>): Pair<Placed, SortDirection>? {
    for (placed in stages) {
        val stage = placed.stage
        if (stage is Stage.Where) continue
        val key = (stage as? Stage.Sort)?.keys?.singleOrNull() ?: return null
        val field = key.expr as? Expr.Field ?: return null
        val name = (field.path.singleOrNull() as? PathStep.Name)?.name
        return if (name == INGESTED_AT && key.nulls == null) placed to key.direction else null
    }
    return null
}

/** Moves each `limit` in front of the `extend` and `project` stages before it: they keep every row, so fewer rows reach them. */
private fun withLimitsMovedForward(stages: List<Placed>): List<Placed> {
    val moved = stages.toMutableList()
    for (index in moved.indices) {
        if (moved[index].stage !is Stage.Limit) continue
        var at = index
        while (at > 0 && (moved[at - 1].stage is Stage.Extend || moved[at - 1].stage is Stage.Project)) {
            val limit = moved[at]
            moved[at] = moved[at - 1]
            moved[at - 1] = limit
            at--
        }
    }
    return moved
}

/**
 * What the conditions at the start of a query let storage skip. Each is something the query
 * asks of every row, so a row outside it is in no result; the query still checks every row.
 */
private class Hints(
    params: QueryParams,
    now: Instant,
    private val budget: RunBudget,
    calendar: Calendar,
) {
    var ids: Set<String>? = null
    var created: TimeRange? = null
    var ingested: TimeRange? = null
    val fields = ArrayList<FieldRange>()

    /** The fields that something was found for, in the order they were met. */
    val names = LinkedHashSet<String>()

    /**
     * Works out what is the same for every row. Apart from the compiler of the run, so that no
     * comparison is reported twice. The work is done a second time here, and counted as such.
     */
    private val constants = ExprCompiler(params, now, budget, calendar)

    fun take(condition: Expr) {
        if (condition !is Expr.Call) return
        when (condition.name) {
            "and" -> {
                condition.arguments.forEach(::take)
            }

            "in" -> {
                if (fieldOf(condition.arguments[0]) == ID) {
                    val list = constantOf(condition.arguments[1]) as? PileValue.List ?: return
                    // Making a set of the list is one pass over it.
                    budget.worked(list.items.size.toLong())
                    only(
                        list.items
                            .filterIsInstance<PileValue.Text>()
                            .map { it.value }
                            .toSet(),
                    )
                }
            }

            "==", "<", "<=", ">", ">=" -> {
                val left = fieldOf(condition.arguments[0])
                val right = fieldOf(condition.arguments[1])
                if (left != null) {
                    compared(left, condition.name, constantOf(condition.arguments[1]) ?: return)
                } else if (right != null) {
                    compared(right, mirrored(condition.name), constantOf(condition.arguments[0]) ?: return)
                }
            }
        }
    }

    /** The name of the field at the top of a row that [expr] reads, or `null` when it is anything else. */
    private fun fieldOf(expr: Expr): String? = ((expr as? Expr.Field)?.path?.singleOrNull() as? PathStep.Name)?.name

    private fun constantOf(expr: Expr): PileValue? =
        if (expr is Expr.Field) {
            null
        } else {
            constants
                .compile(expr)
                .takeIf {
                    it.constant
                }?.value(NO_ROW)
        }

    private fun mirrored(operator: String): String =
        when (operator) {
            "<" -> ">"
            "<=" -> ">="
            ">" -> "<"
            ">=" -> "<="
            else -> operator
        }

    private fun only(wanted: Set<String>) {
        budget.worked(ids?.size?.toLong() ?: 0)
        ids = ids?.intersect(wanted) ?: wanted
        names += ID
    }

    private fun compared(
        field: String,
        operator: String,
        value: PileValue,
    ) {
        when (field) {
            ID -> {
                if (operator == "==" && value is PileValue.Text) only(setOf(value.value))
            }

            CREATED_AT -> {
                val range = rangeOf(operator, value) ?: return
                created = narrowed(created, range)
                names += field
            }

            INGESTED_AT -> {
                val range = rangeOf(operator, value) ?: return
                ingested = narrowed(ingested, range)
                names += field
            }

            UPDATED_AT, DATA -> {}

            else -> {
                if (value !is PileValue.Bool && value !is PileValue.Int && value !is PileValue.Float && value !is PileValue.Text &&
                    value !is PileValue.Time
                ) {
                    return
                }
                fields +=
                    when (operator) {
                        "==" -> FieldRange(field, value, true, value, true)
                        ">" -> FieldRange(field, value, false, null, false)
                        ">=" -> FieldRange(field, value, true, null, false)
                        "<" -> FieldRange(field, null, false, value, false)
                        else -> FieldRange(field, null, false, value, true)
                    }
                names += field
            }
        }
    }

    /** The times that [operator] lets through against [value], which has to be a time. A range ends before its end. */
    private fun rangeOf(
        operator: String,
        value: PileValue,
    ): TimeRange? {
        val time = (value as? PileValue.Time)?.value ?: return null
        val next = time + 1.milliseconds
        return when (operator) {
            "==" -> TimeRange(time, next)
            ">" -> TimeRange(next, null)
            ">=" -> TimeRange(time, null)
            "<" -> TimeRange(null, time)
            else -> TimeRange(null, next)
        }
    }

    private fun narrowed(
        current: TimeRange?,
        by: TimeRange,
    ): TimeRange {
        if (current == null) return by
        val start = listOfNotNull(current.start, by.start).maxOrNull()
        val end = listOfNotNull(current.end, by.end).minOrNull()
        return TimeRange(start, end)
    }
}

/** A key of a `sort`, ready to run. */
internal class SortKeyPlan(
    val expr: Compiled,
    val descending: Boolean,
    val nullsFirst: Boolean,
    /** Whether a value of this key is data that a sort holds besides its row: a value that was worked out for the row. */
    val countsAsHeld: Boolean,
)

/** One step of a plan. It counts the rows of the run it is made for. */
internal sealed class Step(
    val kind: ExplainStep.Kind,
    val damql: String,
    /** What a row that comes into the step counts for as work: the parts of the step's expressions. */
    private val workOfARow: Long,
    val note: String? = null,
) {
    var rowsIn = 0L
        protected set
    var rowsOut = 0L
        protected set

    /** The rows this step gives for the rows it is given. Nothing is read from [input] before the result is. */
    fun rows(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        carriedOut(
            input.onEach {
                rowsIn++
                budget.worked(workOfARow)
            },
            budget,
        ).onEach { rowsOut++ }

    protected abstract fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row>
}

/** Reads the rows of the collection. It has no step before it, so it is no [Step] of the list. */
internal class ReadStep(
    val damql: String,
    val note: String,
) {
    var rowsOut = 0L
        private set

    fun rows(
        stored: Sequence<StoredRow>,
        budget: RunBudget,
    ): Sequence<Row> =
        stored.map { row ->
            budget.rowRead()
            rowsOut++
            RecordRow(row)
        }
}

internal class WhereStep(
    private val condition: Compiled,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Where, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> = input.filter { isTrue(condition.value(it)) }
}

internal class ExtendStep(
    private val columns: List<Pair<String, Compiled>>,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Extend, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> = input.map { row -> row.extended(columns, budget) }
}

internal class ProjectStep(
    private val columns: List<Pair<String, Compiled>>,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Project, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        input.map { row ->
            val projected = LinkedHashMap<String, PileValue>()
            // Each from the row as it came in. A column that is missing is left out.
            for ((name, expr) in columns) expr.value(row)?.let { projected[name] = it }
            ColumnRow(projected)
        }
}

internal class DistinctStep(
    private val columns: List<Pair<String, Compiled>>,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Distinct, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        sequence {
            val met = HashSet<List<PileValue>>()
            for (row in input) {
                // Missing and null are one, reported as null.
                val values = columns.map { (_, expr) -> expr.value(row) ?: PileValue.Null }
                // Telling a row from the ones before it reads its values.
                budget.read(values)
                val key = values.map { normalized(it, budget) }
                if (!met.add(key)) continue
                // What a distinct remembers of a row: its values, and the room that many small things take.
                val bytes = bytesOfAnEntry(values, key, budget)
                budget.rowIsTaken()
                budget.hold(bytes)
                val distinct = LinkedHashMap<String, PileValue>()
                columns.forEachIndexed { index, (name, _) -> distinct[name] = values[index] }
                yield(ColumnRow(distinct))
            }
        }
}

/**
 * What [values] count for that a step remembers under [key], the form of them in which they are told
 * apart: their bytes, those of every list and object that the key has a copy of, and the room that
 * many small things take.
 */
private fun bytesOfAnEntry(
    values: List<PileValue>,
    key: List<PileValue>,
    budget: RunBudget,
): Long {
    var bytes = BYTES_OF_AN_ENTRY
    for ((index, value) in values.withIndex()) {
        val before = bytes
        bytes = budget.measured(value, before)
        if (key[index] !== value && value !is PileValue.Float) bytes += bytes - before
    }
    return bytes
}

private const val TWO_TO_THE_63_AS_FRACTION = 9.223372036854775808E18

/**
 * [value] in the one form that all values at the same place of the order share, so that two of
 * them are equal and hash alike: a fractional number that is whole becomes the whole number. A
 * value in which nothing changes is given back as it is. One that has to be copied is counted as
 * made by the run before it is.
 */
internal fun normalized(
    value: PileValue,
    budget: RunBudget,
): PileValue {
    if (isNormalized(value)) return value
    if (value !is PileValue.Float) budget.making(budget.measured(value))
    return inTheFormOfItsPlace(value)
}

private fun isWhole(number: Double): Boolean =
    number == floor(number) && number >= -TWO_TO_THE_63_AS_FRACTION && number < TWO_TO_THE_63_AS_FRACTION

private fun isNormalized(value: PileValue): Boolean =
    when (value) {
        is PileValue.Float -> !isWhole(value.value)
        is PileValue.List -> value.items.all(::isNormalized)
        is PileValue.Object -> value.fields.values.all(::isNormalized)
        else -> true
    }

private fun inTheFormOfItsPlace(value: PileValue): PileValue =
    when (value) {
        is PileValue.Float -> if (isWhole(value.value)) PileValue.Int(value.value.toLong()) else value
        is PileValue.List -> PileValue.List(value.items.map(::inTheFormOfItsPlace))
        is PileValue.Object -> PileValue.Object(value.fields.mapValues { inTheFormOfItsPlace(it.value) })
        else -> value
    }

/** An aggregate of a `summarize`, ready to run, with what a run counts about it. */
internal class AggregatePlan(
    /** The name of its column. */
    val name: String,
    val function: String,
    val arguments: List<Compiled>,
    /** Where it stands in its query: its stage, and its slot there. */
    val stage: Int,
    val slot: Int,
) {
    /** In how many groups it gave null because the total was one no value can hold, by the kind of number. */
    val groupsTooLarge = LinkedHashMap<TooLarge, Long>()
}

/** One group of a `summarize`: the values the group has in the group columns, and an accumulator for each aggregate. */
private class Group(
    val values: List<PileValue>,
    val accumulators: Array<Accumulator>,
    /** What the group counts for against the limit on memory, apart from what its accumulators hold. */
    val bytes: Long,
)

internal class SummarizeStep(
    private val groupColumns: List<Pair<String, Compiled>>,
    private val aggregates: List<AggregatePlan>,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Summarize, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        sequence {
            // In the order in which the first row of each group came in.
            val groups = LinkedHashMap<List<PileValue>, Group>()
            for (row in input) {
                // Missing and null are one, reported as null.
                val values = groupColumns.map { (_, expr) -> expr.value(row) ?: PileValue.Null }
                // Telling the group of a row from the ones before it reads its values.
                budget.read(values)
                val key = values.map { normalized(it, budget) }
                val group = groups[key] ?: newGroup(values, key, budget).also { groups[key] = it }
                for ((index, aggregate) in aggregates.withIndex()) {
                    val arguments = aggregate.arguments
                    group.accumulators[index].add(arguments.getOrNull(0)?.value(row), arguments.getOrNull(1)?.value(row))
                }
            }
            // Without a group column all rows are one group, also when there is none.
            if (groupColumns.isEmpty() && groups.isEmpty()) groups[emptyList()] = newGroup(emptyList(), emptyList(), budget)
            val each = groups.values.iterator()
            while (each.hasNext()) {
                val group = each.next()
                val columns = LinkedHashMap<String, PileValue>()
                groupColumns.forEachIndexed { index, (name, _) -> columns[name] = group.values[index] }
                var held = group.bytes
                for ((index, aggregate) in aggregates.withIndex()) {
                    val accumulator = group.accumulators[index]
                    columns[aggregate.name] = accumulator.result()
                    accumulator.tooLarge?.let { aggregate.groupsTooLarge[it] = (aggregate.groupsTooLarge[it] ?: 0) + 1 }
                    held += accumulator.heldBytes
                }
                // Whoever takes the row holds it from here on, and nobody holds the group.
                each.remove()
                budget.release(held)
                budget.rowBegins()
                yield(ColumnRow(columns))
            }
        }

    private fun newGroup(
        values: List<PileValue>,
        key: List<PileValue>,
        budget: RunBudget,
    ): Group {
        val bytes = bytesOfAnEntry(values, key, budget) + aggregates.size * BYTES_OF_AN_AGGREGATE
        // All that was made for the row so far went into the values of the group: no aggregate has seen the row yet.
        budget.rowIsTaken()
        budget.hold(bytes)
        return Group(
            values,
            Array(aggregates.size) { accumulatorOf(aggregates[it].function, aggregates[it].arguments.size, budget) },
            bytes,
        )
    }
}

/** A row with the values of the keys it is sorted by, and the place it came in at. */
private class Keyed(
    val row: Row,
    val keys: Array<PileValue?>,
    val arrived: Long,
    /** What the keys count for: the room for each, and the JSON of those that were worked out for the row. */
    val bytesOfKeys: Long,
) {
    /** What the row and its keys count for against the limit on memory. */
    val bytes: Long get() = row.bytes + bytesOfKeys
}

/** What a key of a sort counts for with every row, besides the value that was worked out for it: the place it is kept in. */
private const val BYTES_OF_A_KEY = 16L

private fun keyed(
    row: Row,
    keys: List<SortKeyPlan>,
    arrived: Long,
    budget: RunBudget,
): Keyed {
    var bytesOfKeys = keys.size * BYTES_OF_A_KEY
    budget.making(bytesOfKeys)
    val values =
        Array(keys.size) { index ->
            val value = keys[index].expr.value(row)
            // Measuring a key is one pass over it, also when the row is not kept.
            if (value != null && keys[index].countsAsHeld) bytesOfKeys = budget.measured(value, bytesOfKeys)
            value
        }
    return Keyed(row, values, arrived, bytesOfKeys)
}

/**
 * Gives the rows of [held] in their order, without the first [from] of them. Whoever takes a row
 * holds it from here on, and nobody holds its keys.
 */
private suspend fun SequenceScope<Row>.handOn(
    held: MutableList<Keyed>,
    from: Long,
    budget: RunBudget,
) {
    // From the end of a list turned round, so that a row that was given is not kept by the list.
    held.reverse()
    var index = 0L
    while (held.isNotEmpty()) {
        val each = held.removeAt(held.lastIndex)
        budget.release(each.bytes)
        budget.rowBegins()
        if (index++ >= from) yield(each.row)
    }
}

/**
 * The order of a `sort`: key by key, and rows that are equal in every key as they came in. Each
 * comparison is counted as work of [budget], so a sort is held to the time of its run too.
 */
private fun orderOf(
    keys: List<SortKeyPlan>,
    budget: RunBudget,
): Comparator<Keyed> =
    Comparator { a, b ->
        budget.worked(1)
        for ((index, key) in keys.withIndex()) {
            val byKey = compareKey(a.keys[index], b.keys[index], key, budget)
            if (byKey != 0) return@Comparator byKey
        }
        a.arrived.compareTo(b.arrived)
    }

private fun compareKey(
    a: PileValue?,
    b: PileValue?,
    key: SortKeyPlan,
    budget: RunBudget,
): Int {
    val aIsNothing = a == null || a == PileValue.Null
    val bIsNothing = b == null || b == PileValue.Null
    if (aIsNothing != bIsNothing) return if (aIsNothing == key.nullsFirst) -1 else 1
    val order = PileValueOrder.compare(a, b)
    budget.compared(a, b)
    return if (key.descending) -order else order
}

internal class SortStep(
    private val keys: List<SortKeyPlan>,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Sort, damql, workOfARow) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        sequence {
            val held = ArrayList<Keyed>()
            for (row in input) {
                val keyed = keyed(row, keys, held.size.toLong(), budget)
                budget.hold(keyed.row)
                budget.hold(keyed.bytesOfKeys)
                held += keyed
            }
            held.sortWith(orderOf(keys, budget))
            handOn(held, from = 0, budget)
        }
}

/**
 * A `sort` and the `limit` behind it as one step. It holds only the rows the limit lets through
 * and the ones it drops in front of them: the worst of those it holds goes when a better comes.
 */
internal class TopStep(
    private val keys: List<SortKeyPlan>,
    private val limit: Stage.Limit,
    damql: String,
    workOfARow: Long,
) : Step(ExplainStep.Kind.Top, damql, workOfARow, "as one step that holds ${rowCount(wanted(limit))} at most") {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        sequence {
            val wanted = wanted(limit)
            if (limit.count == 0L) return@sequence
            val order = orderOf(keys, budget)
            // A heap with the worst row on top.
            val heap = ArrayList<Keyed>()
            var arrived = 0L
            for (row in input) {
                val candidate = keyed(row, keys, arrived++, budget)
                if (heap.size < wanted) {
                    budget.hold(candidate.row)
                    budget.hold(candidate.bytesOfKeys)
                    heap += candidate
                    siftUp(heap, heap.lastIndex, order)
                } else if (order.compare(candidate, heap[0]) < 0) {
                    budget.release(heap[0].bytes)
                    budget.hold(candidate.row)
                    budget.hold(candidate.bytesOfKeys)
                    heap[0] = candidate
                    siftDown(heap, 0, order)
                }
            }
            heap.sortWith(order)
            handOn(heap, limit.offset, budget)
        }

    private fun siftUp(
        heap: MutableList<Keyed>,
        from: Int,
        order: Comparator<Keyed>,
    ) {
        var child = from
        while (child > 0) {
            val parent = (child - 1) / 2
            if (order.compare(heap[child], heap[parent]) <= 0) return
            heap[child] = heap[parent].also { heap[parent] = heap[child] }
            child = parent
        }
    }

    private fun siftDown(
        heap: MutableList<Keyed>,
        from: Int,
        order: Comparator<Keyed>,
    ) {
        var parent = from
        while (true) {
            val left = 2 * parent + 1
            if (left >= heap.size) return
            val right = left + 1
            val worse = if (right < heap.size && order.compare(heap[right], heap[left]) > 0) right else left
            if (order.compare(heap[worse], heap[parent]) <= 0) return
            heap[parent] = heap[worse].also { heap[worse] = heap[parent] }
            parent = worse
        }
    }

    private companion object {
        /** How many rows the step holds at most: the ones the limit drops and the ones it gives. */
        fun wanted(limit: Stage.Limit): Int {
            val sum = limit.offset + limit.count
            // More rows than a list can hold are never held: the limit on memory ends the query first.
            return if (sum < 0 || sum > Int.MAX_VALUE) Int.MAX_VALUE else sum.toInt()
        }
    }
}

internal class LimitStep(
    private val count: Long,
    private val offset: Long,
    damql: String,
) : Step(ExplainStep.Kind.Limit, damql, workOfARow = 1) {
    override fun carriedOut(
        input: Sequence<Row>,
        budget: RunBudget,
    ): Sequence<Row> =
        sequence {
            if (count == 0L) return@sequence
            var dropped = 0L
            var given = 0L
            for (row in input) {
                if (dropped < offset) {
                    dropped++
                    continue
                }
                yield(row)
                // Nothing more is asked of the steps before this one.
                if (++given == count) return@sequence
            }
        }
}

/** `1 row`, `5 rows`. */
internal fun rowCount(rows: Long): String = if (rows == 1L) "1 row" else "$rows rows"

internal fun rowCount(rows: Int): String = rowCount(rows.toLong())
