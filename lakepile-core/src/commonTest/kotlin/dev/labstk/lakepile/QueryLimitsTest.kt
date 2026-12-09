package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Protects the limits of a query: their defaults, and that none can be set beyond its hard maximum. */
class QueryLimitsTest {
    @Test
    fun theDefaultsAreTheOnesOfTheSpecification() {
        assertEquals(64 * 1024, QueryLimits.Default.textBytes)
        assertEquals(64, QueryLimits.Default.nestingDepth)
        assertEquals(64, QueryLimits.Default.stages)
    }

    @Test
    fun aLimitLiesBetweenOneAndItsHardMaximum() {
        QueryLimits(textBytes = 1024 * 1024, nestingDepth = 128, stages = 256)
        QueryLimits(textBytes = 1, nestingDepth = 1, stages = 1)

        val failure = assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(textBytes = 1024 * 1024 + 1) }
        assertEquals("The limit textBytes must be between 1 and 1048576; 1048577 is not.", failure.message)
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(nestingDepth = 129) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(stages = 257) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(textBytes = 0) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(nestingDepth = 0) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(stages = 0) }
    }
}
