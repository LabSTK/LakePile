@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.engine

import dev.labstk.lakepile.CollectionSchema
import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.FieldSchema
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.KindMismatch
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryExplanation
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryResult
import dev.labstk.lakepile.QueryStatistics
import dev.labstk.lakepile.QueryToRun
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.compareByCodePoint
import dev.labstk.lakepile.failureOf
import dev.labstk.lakepile.jsonBytes
import dev.labstk.lakepile.printable
import dev.labstk.lakepile.readOnly
import dev.labstk.lakepile.utf8Bytes
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * After how much work a run looks at its clock and at whether its caller has given up. A unit of
 * work is about one small operation: a part of an expression worked out, a character read.
 */
private const val WORK_BETWEEN_LOOKS = 65_536L

/** What reading one row from the collection counts for: reading is the dearest thing a run does. */
private const val WORK_OF_A_ROW_READ = 256L

/** The most warnings a result carries, as the checks of a query give a hundred diagnostics at most. */
private const val MAX_WARNINGS = 100

/** The most fields `describe` lists. */
private const val MAX_FIELDS_DESCRIBED = 1000

/** What to do when a query makes too much: a `limit` or fewer columns in its result do not help. */
internal const val HINT_FOR_WHAT_IS_MADE: String =
    "The limit is the one on what a query holds: queryLimits = QueryLimits(memoryBytes = …), at most ${QueryLimits.MAX_MEMORY_BYTES}."

/**
 * The size of [value] as reading it counts as work: the characters of its texts and names, and one
 * for every value in it. It is never more than the bytes of its JSON.
 */
private fun sizeOf(value: PileValue): Long =
    when (value) {
        is PileValue.Text -> value.value.length.toLong()
        is PileValue.List -> value.items.fold(1L) { size, item -> size + sizeOf(item) }
        is PileValue.Object -> value.fields.entries.fold(1L) { size, (name, item) -> size + name.length + sizeOf(item) }
        else -> 1L
    }

/**
 * What one run of a query may cost, and what it has cost so far (docs/spec/damql.md §8.4).
 * Going beyond a limit ends the run with `limit_exceeded`; nothing of its answer is given.
 *
 * Everything a run does adds to one count of work, wherever it is done: between rows, inside a
 * row, and before the first row is read. Every so much work the run looks at its clock and at
 * its caller, so the limit on time holds whatever a query is made of.
 *
 * Memory is counted in two parts that are held to the limit together: what the steps of the run
 * hold, and what was made for the row in hand. One rule covers both: nothing is made, copied or
 * measured before it is counted. One row is in hand at a time, because the rows are pulled
 * through the steps one by one. What was made for it goes with it, or is held by the step that
 * takes the row.
 */
internal class RunBudget(
    val limits: QueryLimits,
    timeSource: TimeSource,
    private val job: Job?,
) {
    private val started = timeSource.markNow()

    /** The bytes that the steps of the run hold, and what its plan made. */
    private var held = 0L

    /** The bytes of what was made for the row in hand and no step holds yet. */
    private var made = 0L
    private var workSinceTheLastLook = 0L

    /** How many rows were read from the collection. */
    var rowsScanned = 0L
        private set

    /** Counts a row that was read from the collection. */
    fun rowRead() {
        if (rowsScanned >= limits.rowsScanned) {
            throw LakePileException.LimitExceeded(
                "The query read more than ${limits.rowsScanned} rows.",
                "Narrow it with a condition on _ingestedAt or _id, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(rowsScanned = …), at most ${QueryLimits.MAX_ROWS_SCANNED}.",
            )
        }
        rowsScanned++
        rowBegins()
        worked(WORK_OF_A_ROW_READ)
    }

    /** Counts [units] of work that the run does. Every so much work it looks at the clock and at the caller. */
    fun worked(units: Long) {
        workSinceTheLastLook += units
        if (workSinceTheLastLook >= WORK_BETWEEN_LOOKS) look()
    }

    /** Looks at the clock and at the caller now: the run ends when its time is up or its caller has given up. */
    fun look() {
        workSinceTheLastLook = 0
        if (timeIsUp()) {
            throw LakePileException.LimitExceeded(
                "The query ran longer than ${limits.runTime}.",
                "Narrow it, or raise the limit where the lake is opened: queryLimits = QueryLimits(runTime = …), " +
                    "at most ${QueryLimits.MAX_RUN_TIME}.",
            )
        }
        job?.ensureActive()
    }

    /**
     * Counts a comparison of [left] with [right] that was made. Two texts cost the length of the
     * shorter. What two lists or two objects cost is not known without comparing them, so the
     * run looks at its clock after each.
     */
    fun compared(
        left: PileValue?,
        right: PileValue?,
    ) {
        if (left is PileValue.Text && right is PileValue.Text) {
            worked(minOf(left.value.length, right.value.length).toLong())
        } else if ((left is PileValue.List && right is PileValue.List) || (left is PileValue.Object && right is PileValue.Object)) {
            look()
        }
    }

    /**
     * Counts one pass over each of [values] of the row in hand, as a step makes to tell them from
     * the ones it has met. Values that together are larger than what a run may hold are not read
     * to their end.
     */
    fun read(values: List<PileValue>) {
        var size = 0L
        for (value in values) {
            val sizeOfValue = sizeOf(value)
            worked(sizeOfValue)
            size += sizeOfValue
            if (size > limits.memoryBytes) throw holdsTooMuch()
        }
    }

    private fun timeIsUp(): Boolean = started.elapsedNow() > limits.runTime

    private fun holdsTooMuch(): LakePileException =
        LakePileException.LimitExceeded(
            "The query holds more than ${limits.memoryBytes} bytes of rows at one time.",
            "Put a limit directly after the sort, keep fewer columns with project, or raise the limit where the lake is opened: " +
                "queryLimits = QueryLimits(memoryBytes = …), at most ${QueryLimits.MAX_MEMORY_BYTES}.",
        )

    /** Another row is in hand from now on: what was made for the one before it is let go of. */
    fun rowBegins() {
        made = 0
    }

    /** What was made so far belongs to the plan and is held until the run ends. */
    fun planned() {
        held += made
        made = 0
    }

    /**
     * Counts [bytes] that are about to be made for the row in hand: a text, or a copy of a value.
     * Less than nothing when what was counted before turned out smaller.
     */
    fun making(bytes: Long) {
        made += bytes
        if (held + made > limits.memoryBytes) {
            // The failure speaks of the larger part: what to do about the rows that are held is another thing.
            if (held >= made) throw holdsTooMuch()
            throw LakePileException.LimitExceeded(
                "The values that the query makes take more than ${limits.memoryBytes} bytes, together with the rows it holds.",
                HINT_FOR_WHAT_IS_MADE,
            )
        }
    }

    /** A step holds the row in hand from now on. It counts the whole of it, and with that what was made for it. */
    fun rowIsTaken() {
        made = 0
    }

    /** Counts [bytes] of rows that the run holds from now on. */
    fun hold(bytes: Long) {
        held += bytes
        if (held + made > limits.memoryBytes) throw holdsTooMuch()
    }

    /** Measures [row], which is work, and counts it as held from now on. */
    fun hold(row: Row) {
        val bytes = row.measured(this)
        rowIsTaken()
        hold(bytes)
    }

    /**
     * Measures [value] and gives its bytes added to [before], the bytes of what was measured in
     * front of it. Measuring is one pass over the value, which is work. What comes to more than a
     * run may hold is not measured to its end.
     */
    fun measured(
        value: PileValue,
        before: Long = 0,
    ): Long {
        val bytes = jsonBytes(value)
        worked(bytes)
        if (before + bytes > limits.memoryBytes) throw holdsTooMuch()
        return before + bytes
    }

    /** Takes back [bytes] that the run no longer holds, or that another part of it holds from now on. */
    fun release(bytes: Long) {
        held -= bytes
    }
}

/**
 * One run of a query that passed its checks, on the lake as [snapshot] shows it. [collection]
 * is where its rows come from: its own source, or the collection it was handed to.
 */
internal class QueryRun(
    private val snapshot: StorageSnapshot,
    private val checked: QueryToRun,
    private val collection: String,
    private val params: QueryParams,
    private val now: Instant,
    private val limits: QueryLimits,
    timeSource: TimeSource,
    job: Job?,
    rewrites: Boolean,
) {
    private val query = checkNotNull(checked.query) { "a query that could not be read is not run" }
    private val budget = RunBudget(limits, timeSource, job)

    // The budget is there before the plan: what a plan works out once, for every row, is work of the run.
    private val plan = plan(query, collection, params, now, rewrites, budget).also { budget.planned() }

    /** The rows of the query. Nothing is read before they are asked for, and no more than is asked for. */
    private fun rows(): Sequence<Row> =
        plan.steps.fold(plan.read.rows(snapshot.scan(collection, plan.scan), budget)) { rows, step -> step.rows(rows, budget) }

    /** Runs the query for its rows. */
    fun result(): QueryResult {
        val given = ArrayList<PileValue.Object>()
        for (row in rows()) {
            if (given.size >= limits.rowsReturned) throw tooMany("rows")
            budget.hold(row)
            given += row.toObject()
        }
        return QueryResult(plan.columns ?: columnsOfRecords(given), given, statistics(given.size.toLong()), warnings())
    }

    /** Runs the query for the records its rows still are. */
    fun <T> records(recordOf: (StoredRow) -> T): List<T> {
        val given = ArrayList<T>()
        for (row in rows()) {
            if (given.size >= limits.rowsReturned) throw tooMany("records")
            budget.hold(row)
            given += recordOf((row as RecordRow).stored)
        }
        return given
    }

    /**
     * The ids of the records that the condition of a `deleteWhere` is true for. A condition that
     * is true without looking at a record is refused: it would empty the collection.
     */
    fun idsToDelete(): List<String> {
        // In the time zone of the condition: a time without a zone is another moment in another zone.
        val calendar = checkNotNull(Calendar.of(query.timeZone)) { "a condition with a time zone that is not known is not run" }
        val condition = ExprCompiler(params, now, budget, calendar).compile((query.stages.single() as Stage.Where).condition)
        if (condition.constant && isTrue(condition.value(NO_ROW))) {
            throw failureOf(
                listOf(
                    Diagnostic(
                        "always_true",
                        "The condition is true for every record.",
                        "To delete every record of a collection, call clear(). It says what it does.",
                    ),
                ),
            )
        }
        val ids = ArrayList<String>()
        for (row in rows()) {
            val id = (row as RecordRow).stored.id
            budget.hold(utf8Bytes(id))
            ids += id
        }
        return ids
    }

    /** Runs the query and gives what was done in place of its rows. */
    fun explanation(): QueryExplanation {
        var returned = 0L
        rows().forEach { _ -> returned++ }
        val steps = ArrayList<ExplainStep>()
        steps += ExplainStep(ExplainStep.Kind.Read, plan.read.damql, plan.read.note, null, plan.read.rowsOut)
        plan.steps.mapTo(steps) { ExplainStep(it.kind, it.damql, it.note, it.rowsIn, it.rowsOut) }
        val text = StringBuilder(query.toDamql(inlineLiterals = true).text).append("\n\n")
        for ((index, step) in steps.withIndex()) {
            text.append(index + 1).append(". ").append(step.damql)
            step.note?.let { text.append(", ").append(it) }
            text.append(": ")
            val rowsIn = step.rowsIn
            text.append(if (rowsIn == null) rowCount(step.rowsOut) else "${rowCount(rowsIn)} in, ${step.rowsOut} out").append('\n')
        }
        text.append("\nRows read: ${budget.rowsScanned}. Rows returned: $returned.")
        return QueryExplanation(steps, text.toString(), statistics(returned), warnings())
    }

    private fun tooMany(what: String): LakePileException =
        LakePileException.LimitExceeded(
            "The query gives more than ${limits.rowsReturned} $what.",
            "Add a limit stage to the query, or raise the limit where the lake is opened: " +
                "queryLimits = QueryLimits(rowsReturned = …), at most ${QueryLimits.MAX_ROWS_RETURNED}.",
        )

    private fun statistics(returned: Long): QueryStatistics =
        QueryStatistics(
            budget.rowsScanned,
            returned,
            readOnly(
                plan.comparisons.flatMap { comparison ->
                    comparison.mismatches.map { (kinds, rows) -> KindMismatch(comparison.expr.toString(), kinds.first, kinds.second, rows) }
                },
            ),
        )

    /** The warnings of the run: the first hundred, comparisons before sums, each kind in the order of the query. */
    private fun warnings(): List<Diagnostic> = (comparisonsNeverTrue() + sumsTooLarge()).take(MAX_WARNINGS).toList()

    /**
     * A warning for each `sum` and `avg` that was null in a group because its total is one no
     * value can hold: a whole number outside 64 bits, or a fractional number that is not finite.
     */
    private fun sumsTooLarge(): Sequence<Diagnostic> =
        plan.aggregates.asSequence().mapNotNull { aggregate ->
            if (aggregate.groupsTooLarge.isEmpty()) return@mapNotNull null
            val whole = TooLarge.WholeNumber in aggregate.groupsTooLarge
            val groups = aggregate.groupsTooLarge.values.sum()
            checked.diagnostic(
                "sum_too_large",
                "The column '${printable(aggregate.name)}' is too large for a ${if (whole) "whole" else "fractional"} number in " +
                    "${if (groups == 1L) "1 group" else "$groups groups"}, and is null there",
                if (whole) {
                    "A whole number has 64 bits. For an approximate total, add fractional numbers: sum(toFloat(x))."
                } else {
                    "A fractional number goes up to about 1.8e308."
                },
                Diagnostic.Severity.Warning,
                aggregate.stage,
                aggregate.slot,
                emptyList(),
            )
        }

    /**
     * A warning for each comparison that was true for no row and false, in some, for the kinds of
     * its sides alone. The statistics have them all.
     */
    private fun comparisonsNeverTrue(): Sequence<Diagnostic> =
        plan.comparisons
            .asSequence()
            .mapNotNull { comparison ->
                if (comparison.trueRows > 0) return@mapNotNull null
                val (kinds, rows) = comparison.mismatches.maxByOrNull { it.value } ?: return@mapNotNull null
                checked.diagnostic(
                    "kind_mismatch",
                    "The comparison ${comparison.expr} was true for no row: in ${rowCount(rows)} it compared " +
                        "${withArticle(kinds.first)} with ${withArticle(kinds.second)}",
                    whatToDoAbout(comparison.expr, kinds.first, kinds.second),
                    Diagnostic.Severity.Warning,
                    comparison.stage,
                    comparison.slot,
                    comparison.path,
                )
            }
}

/** The four names of a record, then every other name a row has, in the order in which the rows first have them. */
private fun columnsOfRecords(rows: List<PileValue.Object>): List<String> {
    val names = LinkedHashSet(NAMES_WRITTEN_OUT)
    for (row in rows) names.addAll(row.fields.keys)
    return names.toList()
}

private fun withArticle(kind: String): String = if (kind == "int" || kind == "object") "an $kind" else "a $kind"

private fun whatToDoAbout(
    comparison: Expr.Call,
    left: String,
    right: String,
): String {
    val never = if (comparison.name == "==") "never equal" else "never in order"
    val kinds = setOf(left, right)
    return when {
        left == right -> {
            "Two values of the kind $left have no order: only numbers, texts and times do."
        }

        kinds == setOf("time", "text") -> {
            "A time and a text are $never. Give the value as a time: @2026-12-01 in a text, an Instant as a parameter. " +
                "time(…) takes a text in its full form only: \"2026-12-01T00:00:00Z\"."
        }

        "time" in kinds && ("int" in kinds || "float" in kinds) -> {
            "A time and a number are $never. A time is written with @ in front: @2026-11-22, or made from milliseconds: time(…)."
        }

        "text" in kinds && ("int" in kinds || "float" in kinds) -> {
            "A number and a text are $never. Give the value as a number, or turn the text into one: toInt(…) or toFloat(…)."
        }

        else -> {
            "${withArticle(left).replaceFirstChar { it.uppercase() }} and ${withArticle(right)} are $never."
        }
    }
}

/** What `describe` counts about one field. */
private class FieldCount {
    var records = 0L
    val kinds = LinkedHashMap<String, Long>()

    fun count(value: PileValue) {
        records++
        val kind = kindOf(value)
        kinds[kind] = (kinds[kind] ?: 0) + 1
    }
}

/**
 * What the records of [collection] hold (docs/spec/data-model.md §9): every field at the top of
 * their content and one level below, with its kinds. It reads as many records as the limits on
 * running a query allow, and says whether that was all of them.
 */
internal fun describeCollection(
    snapshot: StorageSnapshot,
    collection: String,
    limits: QueryLimits,
    timeSource: TimeSource,
    job: Job?,
): CollectionSchema {
    val started = timeSource.markNow()
    val counts = LinkedHashMap<String, FieldCount>()
    var records = 0L
    var complete = true
    var workSinceTheLastLook = 0L

    fun count(
        path: List<PathStep>,
        value: PileValue,
    ) {
        // A path is written as a query writes one, so that it can be used in a query as it is.
        val written = Expr.Field(path).toString()
        val known = counts[written]
        workSinceTheLastLook++
        when {
            known != null -> known.count(value)
            counts.size < MAX_FIELDS_DESCRIBED -> counts[written] = FieldCount().also { it.count(value) }
            else -> complete = false
        }
    }

    for (row in snapshot.scan(collection, ScanSpec(order = ScanOrder.Arrival))) {
        // A limit ends the reading here, and is no failure: what was seen is given, and that it was not all.
        if (records >= limits.rowsScanned) {
            complete = false
            break
        }
        // The work is counted as a query counts it: a record read, and each field that is counted.
        if (workSinceTheLastLook >= WORK_BETWEEN_LOOKS) {
            workSinceTheLastLook = 0
            if (started.elapsedNow() > limits.runTime) {
                complete = false
                break
            }
            job?.ensureActive()
        }
        records++
        workSinceTheLastLook += WORK_OF_A_ROW_READ
        for ((name, value) in row.payload().fields) {
            val top = PathStep.Name(name)
            count(listOf(top), value)
            if (value is PileValue.Object) {
                for ((inner, below) in value.fields) count(listOf(top, PathStep.Name(inner)), below)
            }
        }
    }
    val fields =
        counts.entries
            .sortedWith { a, b -> compareByCodePoint(a.key, b.key) }
            .map { (path, count) -> FieldSchema(path, count.records, count.kinds) }
    return CollectionSchema(collection, records, complete, fields)
}
