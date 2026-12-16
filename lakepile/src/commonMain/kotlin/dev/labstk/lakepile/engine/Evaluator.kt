@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.PileValueOrder
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.readTime
import dev.labstk.lakepile.timeOfMilliseconds
import dev.labstk.lakepile.utf8Bytes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.truncate
import kotlin.time.Instant
import kotlin.time.TimeSource

// What an expression of DamQL gives: docs/spec/damql.md §6.1, §6.2 and §8. This file and
// Texts.kt are the only place where a query has a meaning; the reader and the builders only
// make the model that is worked out here.

private val TRUE = PileValue.Bool(true)
private val FALSE = PileValue.Bool(false)

internal fun bool(value: Boolean): PileValue = if (value) TRUE else FALSE

/** A condition is true only for the Bool `true`: everything else counts as false, null and missing included. */
internal fun isTrue(value: PileValue?): Boolean = value is PileValue.Bool && value.value

/** The kind of [value] as `typeOf` names it. `null` is a field that is missing. */
internal fun kindOf(value: PileValue?): String =
    when (value) {
        null -> "missing"
        PileValue.Null -> "null"
        is PileValue.Bool -> "bool"
        is PileValue.Int -> "int"
        is PileValue.Float -> "float"
        is PileValue.Text -> "text"
        is PileValue.Time -> "time"
        is PileValue.List -> "list"
        is PileValue.Object -> "object"
    }

/** Whether two values stand at the same place in the order of the data model, a missing one counting as null. */
internal fun sameValue(
    left: PileValue?,
    right: PileValue?,
): Boolean = PileValueOrder.compare(left ?: PileValue.Null, right ?: PileValue.Null) == 0

/** An expression made ready to be worked out row by row. */
internal abstract class Compiled {
    /** The value of the expression for [row], or `null` when it is missing. */
    abstract fun value(row: Row): PileValue?

    /** Whether the value is the same for every row. */
    open val constant: Boolean get() = false
}

/** A value that is the same for every row. */
internal class Constant(
    private val value: PileValue?,
) : Compiled() {
    override fun value(row: Row): PileValue? = value

    override val constant: Boolean get() = true
}

/** A comparison of a query, with what a run counted about it. */
internal class Comparison(
    val expr: Expr.Call,
    val stage: Int,
    val slot: Int,
    val path: List<Int>,
) {
    /** In how many rows it was true. */
    var trueRows: Long = 0

    /** In how many rows it was false for the kinds of its two sides alone, by those kinds. */
    val mismatches = LinkedHashMap<Pair<String, String>, Long>()
}

/**
 * Makes expressions ready to run with the parameters of one run, its one moment [now] and the
 * [calendar] of its time zone. What they do when they are worked out is counted as work of
 * [budget], whose limit on what a run holds also bounds a text that an expression makes.
 * Without one, the default limits hold.
 */
internal class ExprCompiler(
    private val params: QueryParams,
    now: Instant,
    private val budget: RunBudget = RunBudget(QueryLimits.Default, TimeSource.Monotonic, null),
    private val calendar: Calendar = Calendar.Utc,
) {
    /** Every `==`, `<`, `<=`, `>` and `>=` that was compiled, in the order it was met. */
    val comparisons = ArrayList<Comparison>()

    private val now = PileValue.Time(now)

    /** [stage] and [slot] say where in its query [expr] stands, for what is reported about its comparisons. */
    fun compile(
        expr: Expr,
        stage: Int = 0,
        slot: Int = 0,
    ): Compiled = compile(expr, stage, slot, ArrayList())

    /** Compiles the argument number [argument] of the aggregate in [slot] of [stage]. */
    fun compile(
        expr: Expr,
        stage: Int,
        slot: Int,
        argument: Int,
    ): Compiled = compile(expr, stage, slot, arrayListOf(argument))

    private fun compile(
        expr: Expr,
        stage: Int,
        slot: Int,
        path: MutableList<Int>,
    ): Compiled =
        when (expr) {
            is Expr.Literal -> {
                Constant(expr.value)
            }

            // The checks refuse a parameter that was not given before anything is compiled.
            is Expr.Param -> {
                Constant(params[expr.name] ?: PileValue.Null)
            }

            is Expr.Field -> {
                FieldRead(expr.path)
            }

            is Expr.Duration -> {
                Constant(millisecondsOf(expr))
            }

            // A time without a zone is a moment in the time zone of the query.
            is Expr.LocalTime -> {
                Constant(calendar.timeOf(expr))
            }

            is Expr.Call -> {
                val arguments =
                    expr.arguments.mapIndexed { index, argument ->
                        path.add(index)
                        compile(argument, stage, slot, path).also { path.removeAt(path.lastIndex) }
                    }
                call(expr, arguments, stage, slot, path)
            }
        }

    private fun call(
        expr: Expr.Call,
        arguments: List<Compiled>,
        stage: Int,
        slot: Int,
        path: List<Int>,
    ): Compiled {
        val everyArgumentIsConstant = arguments.all { it.constant }
        val node: Compiled =
            when (expr.name) {
                // A side that is the same for every row decides the whole, or leaves it to the other side.
                "and" -> {
                    val decided = arguments.firstOrNull { it.constant }
                    when {
                        decided == null -> And(arguments[0], arguments[1])
                        !isTrue(decided.value(NO_ROW)) -> Constant(FALSE)
                        else -> Truth(arguments.first { it !== decided })
                    }
                }

                "or" -> {
                    val decided = arguments.firstOrNull { it.constant }
                    when {
                        decided == null -> Or(arguments[0], arguments[1])
                        isTrue(decided.value(NO_ROW)) -> Constant(TRUE)
                        else -> Truth(arguments.first { it !== decided })
                    }
                }

                "not" -> {
                    Not(arguments[0])
                }

                "if" -> {
                    If(arguments[0], arguments[1], arguments[2])
                }

                "exists" -> {
                    Exists(arguments[0])
                }

                "typeOf" -> {
                    TypeOf(arguments[0])
                }

                "now" -> {
                    Constant(now)
                }

                "==", "<", "<=", ">", ">=" -> {
                    // Two constants that cannot be compared are left to be counted row by row.
                    val unfoldable =
                        everyArgumentIsConstant && mismatch(expr.name, arguments[0].value(NO_ROW), arguments[1].value(NO_ROW)) != null
                    if (everyArgumentIsConstant && !unfoldable) {
                        val left = arguments[0].value(NO_ROW)
                        val right = arguments[1].value(NO_ROW)
                        Constant(bool(holds(expr.name, left, right))).also { budget.compared(left, right) }
                    } else {
                        val comparison = Comparison(expr, stage, slot, path.toList())
                        comparisons.add(comparison)
                        return Compare(expr.name, arguments[0], arguments[1], comparison, budget)
                    }
                }

                "concat" -> {
                    Strict({ concat(it, budget) }, arguments, budget, readsTexts = true)
                }

                // The unit of bucket is no value: it is read from the query as it is written. The checks refuse anything else there.
                "bucket" -> {
                    val unit = expr.arguments[1] as? Expr.Duration
                    Strict({ if (unit == null) PileValue.Null else calendar.bucket(it[0], unit) }, arguments, budget, readsTexts = false)
                }

                "year" -> {
                    datePart(DatePart.Year, arguments)
                }

                "month" -> {
                    datePart(DatePart.Month, arguments)
                }

                "day" -> {
                    datePart(DatePart.Day, arguments)
                }

                "weekday" -> {
                    datePart(DatePart.Weekday, arguments)
                }

                "hour" -> {
                    datePart(DatePart.Hour, arguments)
                }

                else -> {
                    Strict(strictFunction(expr.name, arguments.size, budget), arguments, budget, expr.name in READ_THEIR_TEXTS)
                }
            }
        return if (everyArgumentIsConstant && !node.constant) Constant(node.value(NO_ROW)) else node
    }

    private fun datePart(
        part: DatePart,
        arguments: List<Compiled>,
    ): Compiled = Strict({ calendar.part(it[0], part) }, arguments, budget, readsTexts = false)
}

/** A row with no column, for working out what reads none. */
internal val NO_ROW: Row = ColumnRow(emptyMap())

/** Whether a value counts as true, as a Bool: what is left of an `and` or an `or` when one side is decided. */
private class Truth(
    private val operand: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = bool(isTrue(operand.value(row)))

    override val constant: Boolean get() = operand.constant
}

private class FieldRead(
    path: List<PathStep>,
) : Compiled() {
    private val first = (path[0] as PathStep.Name).name
    private val steps = path.subList(1, path.size)

    override fun value(row: Row): PileValue? {
        var current: PileValue = row.column(first) ?: return null
        for (step in steps) {
            current =
                when (step) {
                    is PathStep.Name -> (current as? PileValue.Object)?.get(step.name)
                    is PathStep.Index -> (current as? PileValue.List)?.items?.getOrNull(step.index)
                } ?: return null
        }
        return current
    }
}

private class And(
    private val left: Compiled,
    private val right: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = bool(isTrue(left.value(row)) && isTrue(right.value(row)))
}

private class Or(
    private val left: Compiled,
    private val right: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = bool(isTrue(left.value(row)) || isTrue(right.value(row)))
}

private class Not(
    private val operand: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = bool(!isTrue(operand.value(row)))
}

private class If(
    private val condition: Compiled,
    private val then: Compiled,
    private val otherwise: Compiled,
) : Compiled() {
    // The value it chooses is an argument like any other: a missing one counts as null.
    override fun value(row: Row): PileValue =
        (if (isTrue(condition.value(row))) then.value(row) else otherwise.value(row)) ?: PileValue.Null
}

private class Exists(
    private val operand: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = bool(operand.value(row) != null)
}

private class TypeOf(
    private val operand: Compiled,
) : Compiled() {
    override fun value(row: Row): PileValue = PileValue.Text(kindOf(operand.value(row)))
}

private class Compare(
    private val operator: String,
    private val left: Compiled,
    private val right: Compiled,
    private val counted: Comparison,
    private val budget: RunBudget,
) : Compiled() {
    override fun value(row: Row): PileValue {
        val leftValue = left.value(row)
        val rightValue = right.value(row)
        val kinds = mismatch(operator, leftValue, rightValue)
        if (kinds != null) {
            counted.mismatches[kinds] = (counted.mismatches[kinds] ?: 0) + 1
            return FALSE
        }
        val holds = holds(operator, leftValue, rightValue)
        budget.compared(leftValue, rightValue)
        if (holds) counted.trueRows++
        return bool(holds)
    }
}

/**
 * The operators and functions that read a text they are given from end to end, or make a copy
 * of it. The lengths of their texts are counted as work of the run before they start.
 */
private val READ_THEIR_TEXTS =
    setOf(
        "lower",
        "upper",
        "trim",
        "len",
        "substr",
        "=~",
        "contains",
        "containsCaseSensitive",
        "startsWith",
        "startsWithCaseSensitive",
        "endsWith",
        "endsWithCaseSensitive",
        "like",
        "likeCaseSensitive",
        "toInt",
        "toFloat",
        "time",
    )

/**
 * A function that works on values alone: a missing argument counts as null, and the result is a
 * value. With [readsTexts] the lengths of the texts among its arguments count as work.
 */
private class Strict(
    private val function: (Array<PileValue>) -> PileValue,
    private val arguments: List<Compiled>,
    private val budget: RunBudget,
    private val readsTexts: Boolean,
) : Compiled() {
    override fun value(row: Row): PileValue {
        val values = Array(arguments.size) { arguments[it].value(row) ?: PileValue.Null }
        if (readsTexts) {
            var characters = 0L
            for (value in values) if (value is PileValue.Text) characters += value.value.length
            budget.worked(characters)
        }
        return function(values)
    }
}

private fun isNumber(value: PileValue?): Boolean = value is PileValue.Int || value is PileValue.Float

/** Whether the order of the data model holds between two values of these kinds: two numbers, two texts or two times. */
private fun haveAnOrder(
    left: PileValue,
    right: PileValue,
): Boolean =
    (isNumber(left) && isNumber(right)) ||
        (left is PileValue.Text && right is PileValue.Text) ||
        (left is PileValue.Time && right is PileValue.Time)

/**
 * The kinds of the two sides when the comparison is false for them alone: both sides hold a
 * value other than null, and the two cannot be compared. `null` when that is not so.
 */
private fun mismatch(
    operator: String,
    left: PileValue?,
    right: PileValue?,
): Pair<String, String>? {
    if (left == null || right == null || left == PileValue.Null || right == PileValue.Null) return null
    val comparable =
        if (operator ==
            "=="
        ) {
            kindOf(left) == kindOf(right) || (isNumber(left) && isNumber(right))
        } else {
            haveAnOrder(left, right)
        }
    return if (comparable) null else kindOf(left) to kindOf(right)
}

private fun holds(
    operator: String,
    left: PileValue?,
    right: PileValue?,
): Boolean {
    if (operator == "==") return sameValue(left, right)
    if (left == null || right == null || !haveAnOrder(left, right)) return false
    val order = PileValueOrder.compare(left, right)
    return when (operator) {
        "<" -> order < 0
        "<=" -> order <= 0
        ">" -> order > 0
        else -> order >= 0
    }
}

private fun millisecondsOf(duration: Expr.Duration): PileValue {
    val unit =
        when (duration.unit) {
            Expr.Duration.Unit.Seconds -> 1_000L

            Expr.Duration.Unit.Minutes -> 60_000L

            Expr.Duration.Unit.Hours -> 3_600_000L

            Expr.Duration.Unit.Days -> 86_400_000L

            Expr.Duration.Unit.Weeks -> 604_800_000L

            // Months and years have no fixed length; the checks refuse them where a value is expected.
            Expr.Duration.Unit.Months, Expr.Duration.Unit.Years -> return PileValue.Null
        }
    return whole(multiplied(duration.amount, unit))
}

private fun whole(value: Long?): PileValue = if (value == null) PileValue.Null else PileValue.Int(value)

private fun fraction(value: Double): PileValue = if (value.isFinite()) PileValue.Float(value) else PileValue.Null

private fun added(
    left: Long,
    right: Long,
): Long? {
    val sum = left + right
    return if (((left xor sum) and (right xor sum)) < 0) null else sum
}

private fun subtracted(
    left: Long,
    right: Long,
): Long? {
    val difference = left - right
    return if (((left xor right) and (left xor difference)) < 0) null else difference
}

private fun multiplied(
    left: Long,
    right: Long,
): Long? {
    if (left == 0L || right == 0L) return 0
    if ((left == -1L && right == Long.MIN_VALUE) || (right == -1L && left == Long.MIN_VALUE)) return null
    val product = left * right
    return if (product / right != left) null else product
}

private fun asFraction(value: PileValue): Double = if (value is PileValue.Int) value.value.toDouble() else (value as PileValue.Float).value

private fun moved(
    time: PileValue.Time,
    milliseconds: Long?,
): PileValue {
    val moved = milliseconds?.let { added(time.value.toEpochMilliseconds(), it) } ?: return PileValue.Null
    return timeOfMilliseconds(moved) ?: PileValue.Null
}

private fun sum(
    left: PileValue,
    right: PileValue,
): PileValue =
    when {
        left is PileValue.Int && right is PileValue.Int -> whole(added(left.value, right.value))
        isNumber(left) && isNumber(right) -> fraction(asFraction(left) + asFraction(right))
        left is PileValue.Time && right is PileValue.Int -> moved(left, right.value)
        left is PileValue.Int && right is PileValue.Time -> moved(right, left.value)
        else -> PileValue.Null
    }

private fun difference(
    left: PileValue,
    right: PileValue,
): PileValue =
    when {
        left is PileValue.Int && right is PileValue.Int -> {
            whole(subtracted(left.value, right.value))
        }

        isNumber(left) && isNumber(right) -> {
            fraction(asFraction(left) - asFraction(right))
        }

        left is PileValue.Time && right is PileValue.Time -> {
            PileValue.Int(left.value.toEpochMilliseconds() - right.value.toEpochMilliseconds())
        }

        left is PileValue.Time && right is PileValue.Int -> {
            moved(left, subtracted(0, right.value))
        }

        else -> {
            PileValue.Null
        }
    }

private fun product(
    left: PileValue,
    right: PileValue,
): PileValue =
    when {
        left is PileValue.Int && right is PileValue.Int -> whole(multiplied(left.value, right.value))
        isNumber(left) && isNumber(right) -> fraction(asFraction(left) * asFraction(right))
        else -> PileValue.Null
    }

private fun quotient(
    left: PileValue,
    right: PileValue,
): PileValue {
    if (!isNumber(left) || !isNumber(right)) return PileValue.Null
    val divisor = asFraction(right)
    return if (divisor == 0.0) PileValue.Null else fraction(asFraction(left) / divisor)
}

private fun remainder(
    left: PileValue,
    right: PileValue,
): PileValue =
    when {
        left is PileValue.Int && right is PileValue.Int -> {
            when (right.value) {
                0L -> PileValue.Null

                // The one division of whole numbers that overflows; nothing is left over.
                -1L -> PileValue.Int(0)

                else -> PileValue.Int(left.value % right.value)
            }
        }

        isNumber(left) && isNumber(right) -> {
            val divisor = asFraction(right)
            if (divisor == 0.0) PileValue.Null else fraction(asFraction(left).rem(divisor))
        }

        else -> {
            PileValue.Null
        }
    }

private fun negated(value: PileValue): PileValue =
    when (value) {
        is PileValue.Int -> whole(subtracted(0, value.value))
        is PileValue.Float -> PileValue.Float(-value.value)
        else -> PileValue.Null
    }

private const val TWO_TO_THE_63 = 9.223372036854775808E18

/** A fractional number that is whole, as an Int, or null when it lies outside 64 bits. */
private fun wholeOf(value: Double): PileValue =
    if (value >= -TWO_TO_THE_63 &&
        value < TWO_TO_THE_63
    ) {
        PileValue.Int(value.toLong())
    } else {
        PileValue.Null
    }

/** The nearest whole number; a number halfway between two goes away from zero. */
private fun rounded(value: Double): Double {
    // Of the number without its sign: below 0 the part above the next lower whole number would itself be rounded.
    val size = abs(value)
    val below = floor(size)
    val rounded = if (size - below >= 0.5) below + 1 else below
    return if (value < 0 && rounded != 0.0) -rounded else rounded
}

private val POWERS_OF_TEN = doubleArrayOf(1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15)

private fun roundedTo(
    value: PileValue,
    digits: PileValue,
): PileValue {
    if (digits !is PileValue.Int || digits.value !in 0..15) return PileValue.Null
    return when (value) {
        is PileValue.Int -> value
        is PileValue.Float -> POWERS_OF_TEN[digits.value.toInt()].let { fraction(rounded(value.value * it) / it) }
        else -> PileValue.Null
    }
}

private fun toWhole(
    value: PileValue,
    round: (Double) -> Double,
): PileValue =
    when (value) {
        is PileValue.Int -> value
        is PileValue.Float -> wholeOf(round(value.value))
        else -> PileValue.Null
    }

private fun toInt(value: PileValue): PileValue =
    when (value) {
        is PileValue.Int -> value
        is PileValue.Float -> wholeOf(truncate(value.value))
        is PileValue.Text -> whole(wholeNumberOf(value.value))
        is PileValue.Time -> PileValue.Int(value.value.toEpochMilliseconds())
        else -> PileValue.Null
    }

private fun toFloat(value: PileValue): PileValue =
    when (value) {
        is PileValue.Float -> value
        is PileValue.Int -> PileValue.Float(value.value.toDouble())
        is PileValue.Text -> numberOf(value.value)?.let { PileValue.Float(it) } ?: PileValue.Null
        else -> PileValue.Null
    }

private fun toTime(value: PileValue): PileValue =
    when (value) {
        is PileValue.Time -> value
        is PileValue.Text -> readTime(value.value) ?: PileValue.Null
        is PileValue.Int -> timeOfMilliseconds(value.value) ?: PileValue.Null
        else -> PileValue.Null
    }

/**
 * The bytes of UTF-8 that [text] takes. One that holds half of a surrogate pair has no length in
 * UTF-8, and counts as the most its characters can take.
 */
private fun bytesOf(text: String): Long {
    val bytes = utf8Bytes(text)
    return if (bytes == 0L) text.length * MOST_BYTES_OF_A_UNIT else bytes
}

/**
 * The text that [make] gives, counted as made by the run: [length] characters before it is made,
 * and what it turned out to take in bytes afterwards.
 */
private inline fun madeText(
    budget: RunBudget,
    length: Int,
    make: () -> String,
): PileValue {
    budget.making(length.toLong())
    val text = make()
    budget.making(bytesOf(text) - length)
    return PileValue.Text(text)
}

/** The part [range] of [text], which is the text itself when that is all of it. */
private fun partOf(
    text: PileValue.Text,
    range: IntRange,
    budget: RunBudget,
): PileValue {
    val length = range.last + 1 - range.first
    return if (length == text.value.length) text else madeText(budget, length) { text.value.substring(range.first, range.last + 1) }
}

private fun substr(
    arguments: Array<PileValue>,
    budget: RunBudget,
): PileValue {
    val text = arguments[0] as? PileValue.Text ?: return PileValue.Null
    val start = (arguments[1] as? PileValue.Int)?.value ?: return PileValue.Null
    val length = if (arguments.size == 3) (arguments[2] as? PileValue.Int)?.value ?: return PileValue.Null else null
    if (start < 0 || (length != null && length < 0)) return PileValue.Null
    return partOf(text, rangeFrom(text.value, start, length), budget)
}

/**
 * The texts, joined. It is the one function that makes a text longer without end: stage after
 * stage could double one. So one text that is larger than what a query may hold fails with a
 * message of its own. Like every text that is made, it is counted before it is.
 */
private fun concat(
    arguments: Array<PileValue>,
    budget: RunBudget,
): PileValue {
    val mostBytes = budget.limits.memoryBytes
    var length = 0L
    for (argument in arguments) length += (argument as? PileValue.Text)?.value?.length ?: return PileValue.Null
    // A unit of a text takes at least one byte, so a text with more units than the limit has bytes is not measured.
    val bytes = if (length > mostBytes) length else arguments.sumOf { bytesOf((it as PileValue.Text).value) }
    if (bytes > mostBytes) {
        throw LakePileException.LimitExceeded(
            "A text that concat makes takes more than $mostBytes bytes.",
            HINT_FOR_WHAT_IS_MADE,
        )
    }
    budget.making(bytes)
    val joined = StringBuilder(length.toInt())
    for (argument in arguments) joined.append((argument as PileValue.Text).value)
    return PileValue.Text(joined.toString())
}

/** The most bytes of UTF-8 that one unit of a text takes: a pair of surrogates takes four for its two. */
private const val MOST_BYTES_OF_A_UNIT = 3L

/** A function of one text that gives a text, and null for anything else. */
private fun ofText(change: (PileValue.Text) -> PileValue): (Array<PileValue>) -> PileValue =
    { arguments -> (arguments[0] as? PileValue.Text)?.let(change) ?: PileValue.Null }

/** An operator on two texts that is true or false, and false when either side is no text. */
private fun onTexts(
    withoutCase: Boolean,
    test: (String, String) -> Boolean,
): (Array<PileValue>) -> PileValue =
    { arguments ->
        val left = arguments[0]
        val right = arguments[1]
        if (left is PileValue.Text && right is PileValue.Text) {
            bool(if (withoutCase) test(left.value.lowercase(), right.value.lowercase()) else test(left.value, right.value))
        } else {
            FALSE
        }
    }

private fun like(
    withoutCase: Boolean,
    budget: RunBudget,
): (Array<PileValue>) -> PileValue =
    { arguments ->
        val text = arguments[0]
        val pattern = arguments[1]
        if (text is PileValue.Text && pattern is PileValue.Text) {
            checkPattern(pattern.value)
            bool(
                if (withoutCase) {
                    fitsPattern(text.value.lowercase(), pattern.value.lowercase(), budget)
                } else {
                    fitsPattern(text.value, pattern.value, budget)
                },
            )
        } else {
            FALSE
        }
    }

/** Whether [list] is a list that holds an item equal to [value]. Each item it looks at is counted, and what comparing it cost. */
private fun holdsAnEqual(
    list: PileValue,
    value: PileValue,
    budget: RunBudget,
): PileValue {
    if (list !is PileValue.List) return FALSE
    for (item in list.items) {
        budget.worked(1)
        val same = sameValue(item, value)
        budget.compared(item, value)
        if (same) return TRUE
    }
    return FALSE
}

/** Names a function of values, so that a block after `->` is read as the function it is. */
private fun function(body: (Array<PileValue>) -> PileValue): (Array<PileValue>) -> PileValue = body

/** What the operator or function [name] does with [count] arguments. The checks of a query refuse a name that is none. */
private fun strictFunction(
    name: String,
    count: Int,
    budget: RunBudget,
): (Array<PileValue>) -> PileValue =
    when (name) {
        "+" -> function { sum(it[0], it[1]) }

        "-" -> if (count == 1) function { negated(it[0]) } else function { difference(it[0], it[1]) }

        "*" -> function { product(it[0], it[1]) }

        "/" -> function { quotient(it[0], it[1]) }

        "%" -> function { remainder(it[0], it[1]) }

        "!=" -> function { bool(!sameValue(it[0], it[1])).also { _ -> budget.compared(it[0], it[1]) } }

        "=~" -> onTexts(withoutCase = true) { left, right -> left == right }

        "in" -> function { holdsAnEqual(it[1], it[0], budget) }

        "has" -> function { holdsAnEqual(it[0], it[1], budget) }

        "contains" -> onTexts(withoutCase = true, ::containsText)

        "containsCaseSensitive" -> onTexts(withoutCase = false, ::containsText)

        "startsWith" -> onTexts(withoutCase = true) { text, start -> text.startsWith(start) }

        "startsWithCaseSensitive" -> onTexts(withoutCase = false) { text, start -> text.startsWith(start) }

        "endsWith" -> onTexts(withoutCase = true) { text, end -> text.endsWith(end) }

        "endsWithCaseSensitive" -> onTexts(withoutCase = false) { text, end -> text.endsWith(end) }

        "like" -> like(withoutCase = true, budget)

        "likeCaseSensitive" -> like(withoutCase = false, budget)

        "lower" -> ofText { text -> madeText(budget, text.value.length) { text.value.lowercase() } }

        "upper" -> ofText { text -> madeText(budget, text.value.length) { text.value.uppercase() } }

        "trim" -> ofText { text -> partOf(text, trimmedRange(text.value), budget) }

        "len" -> function { length(it[0]) }

        "substr" -> function { substr(it, budget) }

        "abs" -> function { absolute(it[0]) }

        "floor" -> function { toWhole(it[0], ::floor) }

        "ceil" -> function { toWhole(it[0], ::ceil) }

        "round" -> if (count == 1) function { toWhole(it[0], ::rounded) } else function { roundedTo(it[0], it[1]) }

        "toInt" -> function { toInt(it[0]) }

        "toFloat" -> function { toFloat(it[0]) }

        "time" -> function { toTime(it[0]) }

        // Only a fault of LakePile comes here. Null would be an answer, and a wrong one.
        else -> error("'$name' is no function that can be worked out")
    }

private fun length(value: PileValue): PileValue =
    when (value) {
        is PileValue.Text -> PileValue.Int(characterCount(value.value).toLong())
        is PileValue.List -> PileValue.Int(value.items.size.toLong())
        else -> PileValue.Null
    }

private fun absolute(value: PileValue): PileValue =
    when (value) {
        is PileValue.Int -> if (value.value < 0) whole(subtracted(0, value.value)) else value
        is PileValue.Float -> PileValue.Float(abs(value.value))
        else -> PileValue.Null
    }
