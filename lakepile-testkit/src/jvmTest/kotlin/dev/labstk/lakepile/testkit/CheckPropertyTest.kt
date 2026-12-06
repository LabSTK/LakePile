package dev.labstk.lakepile.testkit

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Protects the runner of the property tests: a run is decided by its seed alone, and a failure
 * says enough to run the failing round again on its own.
 */
class CheckPropertyTest {
    @Test
    fun `the same seed draws the same values on every run and another seed draws others`() =
        runTest {
            val first = ArrayList<Long>()
            val second = ArrayList<Long>()
            val other = ArrayList<Long>()

            checkProperty(seed = 42, generator = PileGenerators.seed(), iterations = 50) { first.add(it) }
            checkProperty(seed = 42, generator = PileGenerators.seed(), iterations = 50) { second.add(it) }
            checkProperty(seed = 43, generator = PileGenerators.seed(), iterations = 50) { other.add(it) }

            assertEquals(first, second)
            assertEquals(50, first.toSet().size, "every round draws a value of its own")
            assertNotEquals(first, other)
        }

    @Test
    fun `a failure names the round, the value and the seed that runs that round alone`() =
        runTest {
            val drawn = ArrayList<Long>()

            val failure =
                assertFailsWith<AssertionError> {
                    checkProperty(seed = 7, generator = PileGenerators.seed(), iterations = 100) { value ->
                        drawn.add(value)
                        assertTrue(drawn.size < 31, "thirty values were enough")
                    }
                }

            val message = failure.message.orEmpty()
            assertEquals(31, drawn.size, "the run stops at the first failure")
            assertTrue("round 31 of 100" in message, message)
            assertTrue("<${drawn.last()}>" in message, message)
            assertTrue("thirty values were enough" in message, message)
            val seedOfTheRound =
                Regex("seed = (-?\\d+)")
                    .find(message)
                    ?.groupValues
                    ?.get(1)
                    ?.toLong()
            val again = ArrayList<Long>()
            checkProperty(seed = checkNotNull(seedOfTheRound), generator = PileGenerators.seed(), iterations = 1) { again.add(it) }
            assertEquals(listOf(drawn.last()), again, "the seed in the message draws the failing value first")
        }

    @Test
    fun `the first round of a run draws from the seed itself`() =
        runTest {
            val values = ArrayList<Long>()

            checkProperty(seed = 99, generator = PileGenerators.seed(), iterations = 3) { values.add(it) }

            assertEquals(kotlin.random.Random(99).nextLong(), values.first())
        }
}
