package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.queryParamsOf
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Protects what a lake tells its storage about the first conditions of a query (docs/spec/damql.md
 * §8.5). Storage skips what lies outside a hint, so a hint that is too narrow loses rows without a
 * word. The engine in memory goes by some hints and not by others, so each hint is looked at as it
 * is handed over.
 */
class HintsForStorageTest {
    private val moment = Instant.parse("2026-01-01T00:00:00Z")

    private fun hintOf(condition: String): ScanSpec {
        val params = queryParamsOf("t" to moment)
        val read = DamQL.parse("where $condition", params)
        assertEquals(emptyList(), read.diagnostics, condition)
        val budget = RunBudget(QueryLimits.Default, TimeSource.Monotonic, null)
        return plan(read.query!!, "events", params, moment, rewrites = true, budget).scan
    }

    @Test
    fun aConditionOnAFieldGivesTheRangeItAsksForFromEitherSide() {
        val five = PileValue.Int(5)
        val ranges =
            mapOf(
                "n == 5" to FieldRange("n", five, true, five, true),
                "n > 5" to FieldRange("n", five, false, null, false),
                "n >= 5" to FieldRange("n", five, true, null, false),
                "n < 5" to FieldRange("n", null, false, five, false),
                "n <= 5" to FieldRange("n", null, false, five, true),
                "5 == n" to FieldRange("n", five, true, five, true),
                "5 < n" to FieldRange("n", five, false, null, false),
                "5 <= n" to FieldRange("n", five, true, null, false),
                "5 > n" to FieldRange("n", null, false, five, false),
                "5 >= n" to FieldRange("n", null, false, five, true),
            )
        for ((condition, range) in ranges) assertEquals(listOf(range), hintOf(condition).fieldRanges, condition)
    }

    @Test
    fun aConditionOnATimeOfTheRecordGivesTheRangeItAsksForFromEitherSide() {
        val next = moment + 1.milliseconds
        val ranges =
            mapOf(
                "_createdAt == :t" to TimeRange(moment, next),
                "_createdAt > :t" to TimeRange(next, null),
                "_createdAt >= :t" to TimeRange(moment, null),
                "_createdAt < :t" to TimeRange(null, moment),
                "_createdAt <= :t" to TimeRange(null, next),
                ":t == _createdAt" to TimeRange(moment, next),
                ":t < _createdAt" to TimeRange(next, null),
                ":t <= _createdAt" to TimeRange(moment, null),
                ":t > _createdAt" to TimeRange(null, moment),
                ":t >= _createdAt" to TimeRange(null, next),
            )
        for ((condition, range) in ranges) {
            assertEquals(range, hintOf(condition).createdRange, condition)
            val onArrival = condition.replace("_createdAt", "_ingestedAt")
            assertEquals(range, hintOf(onArrival).ingestedRange, onArrival)
        }
    }

    @Test
    fun aQueryByATimeOfTheRecordGivesTheRowsItAsksForAlsoAtTheEdge(): TestResult =
        queryTest { under ->
            val start = under.clock.time
            // Three records a second apart. The time that is asked for is that of the second.
            under.store(*Array(3) { pileObject { "n" to it } })
            val expected =
                mapOf(
                    "NAME == :t" to listOf(2),
                    "NAME > :t" to listOf(3),
                    "NAME >= :t" to listOf(2, 3),
                    "NAME < :t" to listOf(1),
                    "NAME <= :t" to listOf(1, 2),
                    ":t == NAME" to listOf(2),
                    ":t < NAME" to listOf(3),
                    ":t <= NAME" to listOf(2, 3),
                    ":t > NAME" to listOf(1),
                    ":t >= NAME" to listOf(1, 2),
                )
            for (name in listOf("_createdAt", "_ingestedAt")) {
                for ((condition, numbers) in expected) {
                    val text = condition.replace("NAME", name)
                    assertEquals(numbers, numbers(under.lake.collection("events").find("where $text", "t" to start + 1.seconds)), text)
                }
            }
        }
}
