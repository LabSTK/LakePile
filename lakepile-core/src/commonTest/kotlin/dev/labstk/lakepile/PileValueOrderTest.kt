package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import dev.labstk.lakepile.testkit.nextPileValue
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Protects the one order of all values, which sorting and grouping are built on. */
class PileValueOrderTest {
    private fun compare(
        a: PileValue?,
        b: PileValue?,
    ): Int = PileValueOrder.compare(a, b).sign

    @Test
    fun theKindsComeInTheDocumentedOrderAndEachKindIsOrderedWithinItself() {
        val twoToThe53 = 9_007_199_254_740_992L
        val inOrder =
            listOf(
                null, // a missing field
                PileValue.Null,
                PileValue.Bool(false),
                PileValue.Bool(true),
                PileValue.Float(-9.3E18),
                PileValue.Int(Long.MIN_VALUE + 1),
                PileValue.Int(-1),
                PileValue.Float(-0.5),
                PileValue.Int(0),
                PileValue.Float(0.5),
                PileValue.Int(1),
                PileValue.Float(1.5),
                PileValue.Int(twoToThe53 - 1),
                PileValue.Float(9.007199254740992E15),
                PileValue.Int(twoToThe53 + 1),
                PileValue.Float(9.007199254740994E15),
                PileValue.Int(Long.MAX_VALUE),
                PileValue.Float(9.223372036854775807E18),
                PileValue.Float(1.0E300),
                PileValue.Time(Instant.parse("2020-01-01T00:00:00Z")),
                PileValue.Time(Instant.parse("2020-01-01T00:00:00.001Z")),
                PileValue.Text(""),
                PileValue.Text("B"),
                PileValue.Text("a"),
                PileValue.Text("aa"),
                PileValue.Text("\uFFFF"),
                PileValue.Text("\uD83D\uDE00"), // U+1F600, which UTF-16 would put before U+FFFF
                pileListOf(),
                pileListOf(1),
                pileListOf(1, 0),
                pileListOf(2),
                pileObject { },
                pileObject { "a" to 1 },
                pileObject {
                    "b" to 0
                    "a" to 1
                },
                pileObject { "a" to 2 },
                pileObject { "b" to 0 },
            )
        for (first in inOrder.indices) {
            for (second in inOrder.indices) {
                assertEquals(
                    first.compareTo(second).sign,
                    compare(inOrder[first], inOrder[second]),
                    "${inOrder[first]} against ${inOrder[second]}",
                )
            }
        }
    }

    @Test
    fun aWholeNumberAndAFractionalOneAreComparedByTheirExactValue() {
        val twoToThe53 = 9_007_199_254_740_992L

        assertEquals(0, compare(PileValue.Int(twoToThe53), PileValue.Float(9.007199254740992E15)))
        assertEquals(1, compare(PileValue.Int(twoToThe53 + 1), PileValue.Float(9.007199254740992E15)), "as doubles the two are equal")
        assertEquals(-1, compare(PileValue.Float(9.007199254740992E15), PileValue.Int(twoToThe53 + 1)))
        assertEquals(-1, compare(PileValue.Int(Long.MAX_VALUE), PileValue.Float(9.223372036854775807E18)), "2^63 is above every Int")
        assertEquals(0, compare(PileValue.Int(Long.MIN_VALUE), PileValue.Float(-9.223372036854775808E18)))
        assertEquals(1, compare(PileValue.Int(Long.MIN_VALUE), PileValue.Float(-9.3E18)))
        assertEquals(0, compare(PileValue.Int(1), PileValue.Float(1.0)))
        assertEquals(0, compare(PileValue.Float(0.0), PileValue.Float(-0.0)))
        assertEquals(0, compare(PileValue.Int(0), PileValue.Float(-0.0)))
        assertEquals(-1, compare(PileValue.Int(-1), PileValue.Float(-0.5)))
    }

    @Test
    fun theOrderIsATotalOrderOverAnyValues(): TestResult =
        runTest {
            checkProperty(seed = 4, generator = PileGenerators.seed(), iterations = 3000) { seed ->
                val random = Random(seed)

                fun draw(): PileValue? = if (random.nextInt(12) == 0) null else random.nextPileValue(2)
                val a = draw()
                val b = draw()
                val c = draw()

                assertEquals(0, compare(a, a), "$a against itself")
                assertEquals(-compare(b, a), compare(a, b), "$a against $b, both ways")
                if (a == b) assertEquals(0, compare(a, b), "equal values: $a")
                val sorted = listOf(a, b, c).sortedWith(PileValueOrder)
                assertTrue(compare(sorted[0], sorted[1]) <= 0 && compare(sorted[1], sorted[2]) <= 0, "sorted: $sorted")
                assertTrue(compare(sorted[0], sorted[2]) <= 0, "not transitive: $sorted")
                if (compare(a, b) == 0 && compare(b, c) == 0) assertEquals(0, compare(a, c), "$a, $b, $c")
            }
        }
}
