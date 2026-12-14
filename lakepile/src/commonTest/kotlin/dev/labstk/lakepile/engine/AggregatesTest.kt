package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.PileValueOrder
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.testkit.checkProperty
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

/**
 * Protects the aggregates as the things they are built from (docs/spec/damql.md §6.3): that the
 * rows of a group can be added in two halves and the halves merged, which a later version needs
 * to keep an answer up to date, and that a total of whole numbers is exact beyond 64 bits.
 */
class AggregatesTest {
    private val functions = listOf("count", "sum", "avg", "min", "max", "countDistinct", "first", "last", "argMax", "argMin")

    private fun budget() = RunBudget(QueryLimits.Default, TimeSource.Monotonic, null)

    private fun accumulator(function: String): Accumulator = accumulatorOf(function, if (function.startsWith("arg")) 2 else 1, budget())

    /** Values of the kinds that meet in one field: mostly numbers near the edges of 64 bits, some texts, nulls and gaps. */
    private fun Random.nextMixed(): PileValue? =
        when (nextInt(12)) {
            0 -> null

            1 -> PileValue.Null

            2 -> PileValue.Text(listOf("a", "b", "ab", "")[nextInt(4)])

            3 -> PileValue.Bool(nextBoolean())

            // Fractional numbers of about one size. Where a huge one swallows a small one, the grouping of an
            // addition decides what is left, and the sum of two halves is not the sum of the whole: that is what
            // "approximate" means for a sum of fractional numbers, and no property of this test.
            4, 5 -> PileValue.Float(listOf(0.5, -0.25, 1.0, 2.0, 1024.5, -1024.5, 3.0)[nextInt(7)])

            6 -> PileValue.Int(listOf(Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE - 1, Long.MIN_VALUE + 1)[nextInt(4)])

            else -> PileValue.Int(nextLong(-3, 4))
        }

    private class Rows(
        random: Random,
        next: Random.() -> PileValue?,
    ) {
        val rows: List<Pair<PileValue?, PileValue?>> = List(random.nextInt(12)) { random.next() to random.next() }
        val cut: Int = random.nextInt(rows.size + 1)

        override fun toString(): String = "$rows cut at $cut"
    }

    private fun Accumulator.addAll(rows: List<Pair<PileValue?, PileValue?>>) = rows.forEach { (first, second) -> add(first, second) }

    private fun assertSame(
        expected: PileValue,
        actual: PileValue,
        what: String,
    ) {
        if (expected is PileValue.Float && actual is PileValue.Float) {
            // Fractional numbers that are added in another grouping differ in their last digits.
            val tolerance = 1e-9 * maxOf(abs(expected.value), abs(actual.value), 1.0)
            assertTrue(abs(expected.value - actual.value) <= tolerance, "$what: expected $expected, got $actual")
        } else {
            assertEquals(expected, actual, what)
        }
    }

    @Test
    fun twoHalvesThatAreMergedGiveWhatTheWholeGives(): TestResult =
        runTest {
            checkProperty(11, { Rows(it) { nextMixed() } }, 2000) { scenario ->
                for (function in functions) {
                    val whole = accumulator(function).also { it.addAll(scenario.rows) }
                    val first = accumulator(function).also { it.addAll(scenario.rows.subList(0, scenario.cut)) }
                    val second = accumulator(function).also { it.addAll(scenario.rows.subList(scenario.cut, scenario.rows.size)) }

                    first.merge(second)

                    assertSame(whole.result(), first.result(), function)
                    assertEquals(whole.tooLarge, first.tooLarge, "$function, whether it was too large")
                }
            }
        }

    @Test
    fun aSumOfWholeNumbersDoesNotDependOnTheirOrder(): TestResult =
        runTest {
            checkProperty(
                13,
                { Rows(it) { PileValue.Int(listOf(Long.MAX_VALUE, Long.MIN_VALUE, 1L, -1L, 7L)[nextInt(5)]) } },
                2000,
            ) { scenario ->
                val inOrder = accumulator("sum").also { it.addAll(scenario.rows) }
                val reversed = accumulator("sum").also { it.addAll(scenario.rows.reversed()) }

                assertEquals(inOrder.result(), reversed.result())
                assertEquals(inOrder.tooLarge, reversed.tooLarge)
                // What it gives is the sum that numbers without a limit give: so many times 2 to the power of 63, and a little.
                var timesTwoToThe63 = 0
                var little = 0L
                for ((value, _) in scenario.rows) {
                    when (val number = (value as PileValue.Int).value) {
                        Long.MAX_VALUE -> {
                            timesTwoToThe63++
                            little--
                        }

                        Long.MIN_VALUE -> {
                            timesTwoToThe63--
                        }

                        else -> {
                            little += number
                        }
                    }
                }
                val expected =
                    when {
                        timesTwoToThe63 == 0 -> PileValue.Int(little)
                        timesTwoToThe63 == 1 && little < 0 -> PileValue.Int(Long.MAX_VALUE + (little + 1))
                        timesTwoToThe63 == -1 && little >= 0 -> PileValue.Int(Long.MIN_VALUE + little)
                        else -> PileValue.Null
                    }
                assertEquals(expected, inOrder.result())
                assertEquals(if (expected == PileValue.Null) TooLarge.WholeNumber else null, inOrder.tooLarge)
            }
        }

    @Test
    fun minAndMaxAreTheEndsOfTheOrderOfTheDataModelOverWhatIsThere() =
        runTest {
            checkProperty(17, { Rows(it) { nextMixed() } }, 1000) { scenario ->
                val present = scenario.rows.mapNotNull { it.first }.filter { it != PileValue.Null }
                val smallest = accumulator("min").also { it.addAll(scenario.rows) }.result()
                val largest = accumulator("max").also { it.addAll(scenario.rows) }.result()

                if (present.isEmpty()) {
                    assertEquals(PileValue.Null, smallest)
                    assertEquals(PileValue.Null, largest)
                } else {
                    // Of several that stand at the same place, the first that was met.
                    assertEquals(present.first { other -> present.all { PileValueOrder.compare(other, it) <= 0 } }, smallest)
                    assertEquals(present.first { other -> present.all { PileValueOrder.compare(other, it) >= 0 } }, largest)
                }
            }
        }

    @Test
    fun anAggregateThatDoesNotExistIsAFaultOfTheLakeAndNotOfAQuery() {
        try {
            accumulatorOf("median", 1, budget())
            fail("an accumulator was made for a function that is no aggregate")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("median"))
        }
    }
}
