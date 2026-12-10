package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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

    @Test
    fun theLimitsOnRunningAQueryHaveTheDefaultsOfTheSpecification() {
        assertEquals(10_000_000L, QueryLimits.Default.rowsScanned)
        assertEquals(10_000, QueryLimits.Default.rowsReturned)
        assertEquals(64L * 1024 * 1024, QueryLimits.Default.memoryBytes)
        assertEquals(30.seconds, QueryLimits.Default.runTime)
    }

    @Test
    fun aLimitOnRunningAQueryLiesBetweenOneAndItsHardMaximum() {
        QueryLimits(rowsScanned = 1_000_000_000_000, rowsReturned = 1_000_000, memoryBytes = 1024L * 1024 * 1024, runTime = 1.hours)
        QueryLimits(rowsScanned = 1, rowsReturned = 1, memoryBytes = 1, runTime = 1.milliseconds)

        val failure = assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(rowsReturned = 1_000_001) }
        assertEquals("The limit rowsReturned must be between 1 and 1000000; 1000001 is not.", failure.message)
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(rowsScanned = 1_000_000_000_001) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(memoryBytes = 1024L * 1024 * 1024 + 1) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(rowsScanned = 0) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(rowsReturned = 0) }
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(memoryBytes = 0) }
        val time = assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(runTime = 1.hours + 1.milliseconds) }
        assertEquals("The limit runTime must be between 1 millisecond and 1 hour.", time.message)
        assertFailsWith<LakePileException.InvalidArgument> { QueryLimits(runTime = 0.seconds) }
    }
}
