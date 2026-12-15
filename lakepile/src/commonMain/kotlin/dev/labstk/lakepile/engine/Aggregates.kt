@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.engine

import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.PileValueOrder
import dev.labstk.lakepile.jsonBytes

// What the aggregates of DamQL give: docs/spec/damql.md §6.3. An aggregate is an accumulator:
// it is given the rows of a group one by one, and says at the end what they come to.

/** What a group or a remembered value counts for against the limit on memory, besides its data. */
internal const val BYTES_OF_AN_ENTRY = 64L

/** What one aggregate of one group counts for against the limit on memory, besides what it holds. */
internal const val BYTES_OF_AN_AGGREGATE = 32L

/** Why an aggregate gave null where it had numbers to add: the total is one that no value can hold. */
internal enum class TooLarge {
    /** A sum of whole numbers that lies outside 64 bits. */
    WholeNumber,

    /** A sum or an average that is not finite. */
    FractionalNumber,
}

/**
 * One aggregate over the rows of one group. The rows are added in the order they come in.
 *
 * Two accumulators of the same aggregate can be merged: one that was given the first rows of a
 * group, and one that was given the rows after them, give together what one accumulator gives
 * for all the rows. Nothing merges accumulators yet; keeping an answer up to date will.
 */
internal abstract class Accumulator {
    /** The bytes of the values this accumulator holds at the moment, as the limit on memory counts them. */
    var heldBytes = 0L
        protected set

    /** Adds a row: the values of the arguments of the aggregate for it. `null` is an argument that is missing, or that the aggregate does not have. */
    abstract fun add(
        first: PileValue?,
        second: PileValue?,
    )

    /**
     * Adds the rows that [later] was given, which come after the rows of this one. [later] is not
     * used again, and whoever merges lets go of what it held.
     */
    abstract fun merge(later: Accumulator)

    /** What the rows that were added come to. */
    abstract fun result(): PileValue

    /** Why [result] is null although there were numbers to add, or `null` when that is not so. */
    open val tooLarge: TooLarge? get() = null
}

/** Whether an aggregate skips [value]: every aggregate skips what is missing or null. */
private fun isNothing(value: PileValue?): Boolean = value == null || value == PileValue.Null

/** `count()`: the rows. */
private class CountRows : Accumulator() {
    private var rows = 0L

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        rows++
    }

    override fun merge(later: Accumulator) {
        rows += (later as CountRows).rows
    }

    override fun result(): PileValue = PileValue.Int(rows)
}

/** `count(x)`: the rows in which `x` is there and not null. */
private class CountValues : Accumulator() {
    private var rows = 0L

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        if (!isNothing(first)) rows++
    }

    override fun merge(later: Accumulator) {
        rows += (later as CountValues).rows
    }

    override fun result(): PileValue = PileValue.Int(rows)
}

private const val TWO_TO_THE_64 = 18446744073709551616.0

/**
 * The numbers of a group, added. The whole numbers are added in 128 bits: more rows than a lake
 * can hold do not fill them, so their total is exact and the same in every order. The
 * fractional numbers are added to one another as they come.
 */
private class Numbers {
    /** The upper and the lower 64 bits of the total of the whole numbers, in two's complement. */
    private var high = 0L
    private var low = 0L
    private var fractions = 0.0
    var hasAFraction = false
        private set
    var count = 0L
        private set

    fun add(value: PileValue?) {
        when (value) {
            is PileValue.Int -> {
                addWhole(if (value.value < 0) -1L else 0L, value.value)
                count++
            }

            is PileValue.Float -> {
                fractions += value.value
                hasAFraction = true
                count++
            }

            else -> {}
        }
    }

    fun add(later: Numbers) {
        addWhole(later.high, later.low)
        fractions += later.fractions
        hasAFraction = hasAFraction || later.hasAFraction
        count += later.count
    }

    private fun addWhole(
        otherHigh: Long,
        otherLow: Long,
    ) {
        val sum = low + otherLow
        // The lower halves are numbers without a sign: their sum is smaller than one of them exactly when it went round.
        val carry = if (sum.toULong() < low.toULong()) 1L else 0L
        low = sum
        high += otherHigh + carry
    }

    /** The total of the whole numbers when an `Int` holds it, or `null`. */
    fun wholeTotal(): Long? = if ((high == 0L && low >= 0) || (high == -1L && low < 0)) low else null

    /** The total of all the numbers as a fractional number. It can be infinite, or no number at all. */
    fun total(): Double {
        val whole = wholeTotal()?.toDouble() ?: (high.toDouble() * TWO_TO_THE_64 + low.toULong().toDouble())
        return if (hasAFraction) whole + fractions else whole
    }
}

/** `sum(x)`. */
private class Sum : Accumulator() {
    private val numbers = Numbers()

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) = numbers.add(first)

    override fun merge(later: Accumulator) = numbers.add((later as Sum).numbers)

    override fun result(): PileValue =
        if (numbers.hasAFraction) {
            numbers.total().let { if (it.isFinite()) PileValue.Float(it) else PileValue.Null }
        } else {
            numbers.wholeTotal()?.let { PileValue.Int(it) } ?: PileValue.Null
        }

    override val tooLarge: TooLarge?
        get() =
            when {
                result() != PileValue.Null -> null
                numbers.hasAFraction -> TooLarge.FractionalNumber
                else -> TooLarge.WholeNumber
            }
}

/** `avg(x)`. */
private class Average : Accumulator() {
    private val numbers = Numbers()

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) = numbers.add(first)

    override fun merge(later: Accumulator) = numbers.add((later as Average).numbers)

    override fun result(): PileValue {
        if (numbers.count == 0L) return PileValue.Null
        val average = numbers.total() / numbers.count
        return if (average.isFinite()) PileValue.Float(average) else PileValue.Null
    }

    override val tooLarge: TooLarge? get() = if (numbers.count > 0 && result() == PileValue.Null) TooLarge.FractionalNumber else null
}

/** An accumulator that holds values of rows, and counts them against the limit on memory. */
private abstract class Holding(
    protected val budget: RunBudget,
) : Accumulator() {
    /**
     * Counts [value] as held from now on, in place of one that counted [insteadBytes], and gives
     * what it counts. Working that out is one pass over the value, which is work of the run.
     */
    protected fun hold(
        value: PileValue?,
        insteadBytes: Long,
    ): Long {
        if (value == null) {
            letGo(insteadBytes)
            return 0L
        }
        val bytes = jsonBytes(value)
        budget.worked(bytes)
        if (bytes > insteadBytes) {
            heldBytes += bytes - insteadBytes
            budget.hold(bytes - insteadBytes)
        } else {
            letGo(insteadBytes - bytes)
        }
        return bytes
    }

    private fun letGo(bytes: Long) {
        heldBytes -= bytes
        budget.release(bytes)
    }
}

/**
 * `min(x)` and `max(x)`: the value that stands first, or last, in the order of the data model.
 * Of several that stand at the same place the first that was met is kept.
 */
private class Extreme(
    private val largest: Boolean,
    budget: RunBudget,
) : Holding(budget) {
    private var best: PileValue? = null
    private var bytesOfBest = 0L

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        if (first == null || first == PileValue.Null) return
        val current = best
        if (current != null) {
            val order = PileValueOrder.compare(first, current)
            budget.compared(first, current)
            if (if (largest) order <= 0 else order >= 0) return
        }
        bytesOfBest = hold(first, bytesOfBest)
        best = first
    }

    override fun merge(later: Accumulator) {
        add((later as Extreme).best, null)
    }

    override fun result(): PileValue = best ?: PileValue.Null
}

/** `first(x)` and `last(x)`: the first, or the last, value that is there, in the order the rows come in. */
private class End(
    private val last: Boolean,
    budget: RunBudget,
) : Holding(budget) {
    private var kept: PileValue? = null
    private var bytesOfKept = 0L

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        if (first == null || first == PileValue.Null) return
        if (!last && kept != null) return
        bytesOfKept = hold(first, bytesOfKept)
        kept = first
    }

    override fun merge(later: Accumulator) {
        add((later as End).kept, null)
    }

    override fun result(): PileValue = kept ?: PileValue.Null
}

/**
 * `argMax(by, value)` and `argMin(by, value)`: the value of the row in which `by` is largest, or
 * smallest. Of several rows that are equal in it the first is kept.
 */
private class Chosen(
    private val largest: Boolean,
    budget: RunBudget,
) : Holding(budget) {
    private var bestBy: PileValue? = null
    private var itsValue: PileValue? = null
    private var bytesOfBestBy = 0L
    private var bytesOfItsValue = 0L

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        if (first == null || first == PileValue.Null) return
        val current = bestBy
        if (current != null) {
            val order = PileValueOrder.compare(first, current)
            budget.compared(first, current)
            if (if (largest) order <= 0 else order >= 0) return
        }
        bytesOfBestBy = hold(first, bytesOfBestBy)
        bytesOfItsValue = hold(second, bytesOfItsValue)
        bestBy = first
        itsValue = second
    }

    override fun merge(later: Accumulator) {
        later as Chosen
        add(later.bestBy, later.itsValue)
    }

    override fun result(): PileValue = itsValue ?: PileValue.Null
}

/** `countDistinct(x)`: how many different values there are. Two are the same when `==` holds for them. */
private class CountDistinct(
    private val budget: RunBudget,
) : Accumulator() {
    private val met = HashSet<PileValue>()

    override fun add(
        first: PileValue?,
        second: PileValue?,
    ) {
        if (first == null || first == PileValue.Null) return
        // Telling a value from the ones before it reads it.
        budget.read(first)
        if (!met.add(normalized(first))) return
        val bytes = jsonBytes(first) + BYTES_OF_AN_ENTRY
        heldBytes += bytes
        budget.hold(bytes)
    }

    override fun merge(later: Accumulator) {
        for (value in (later as CountDistinct).met) add(value, null)
    }

    override fun result(): PileValue = PileValue.Int(met.size.toLong())
}

/**
 * A new accumulator of the aggregate [function] with [argumentCount] arguments. What it holds is
 * counted against the limit on memory of [budget], and what it compares and measures as work. The checks of a
 * query refuse a function that is no aggregate before anything is planned.
 */
internal fun accumulatorOf(
    function: String,
    argumentCount: Int,
    budget: RunBudget,
): Accumulator =
    when (function) {
        "count" -> if (argumentCount == 0) CountRows() else CountValues()
        "sum" -> Sum()
        "avg" -> Average()
        "min" -> Extreme(largest = false, budget)
        "max" -> Extreme(largest = true, budget)
        "countDistinct" -> CountDistinct(budget)
        "first" -> End(last = false, budget)
        "last" -> End(last = true, budget)
        "argMax" -> Chosen(largest = true, budget)
        "argMin" -> Chosen(largest = false, budget)
        else -> error("'$function' is no aggregate")
    }
