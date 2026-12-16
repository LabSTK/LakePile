package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryResult
import dev.labstk.lakepile.openInMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.LakeUnderTest
import dev.labstk.lakepile.testkit.SteppingTimeSource
import dev.labstk.lakepile.testkit.lakeTest
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// What the tests of running a query share: a lake in memory with ids that count up and a clock
// that the test moves, and five records that differ in the ways a query has to tell apart.

internal fun queryTest(
    limits: PileLimits = PileLimits.Default,
    queryLimits: QueryLimits = QueryLimits.Default,
    timeSource: TimeSource = SteppingTimeSource(),
    test: suspend TestScope.(LakeUnderTest) -> Unit,
): TestResult = lakeTest(::openInMemory, limits, queryLimits, timeSource, test = test)

/** Stores [records] in [collection] one second apart, so that they arrive in this order, under the ids id-000001, … */
internal suspend fun LakeUnderTest.store(
    vararg records: PileValue.Object,
    collection: String = "events",
) {
    for (record in records) {
        lake.collection(collection).add(record)
        clock.advance(1.seconds)
    }
}

/** Five records: a field of mixed kinds, one that is missing here and null there, a list and an object. */
internal val FIVE_EVENTS: Array<PileValue.Object> =
    arrayOf(
        pileObject {
            "n" to 3
            "type" to "run"
            "tags" to listOf("a", "b")
            "route" to pileObject { "name" to "river" }
        },
        pileObject {
            "n" to 1
            "type" to "swim"
            "note" to null
        },
        pileObject {
            "n" to 2.0
            "type" to "run"
        },
        pileObject {
            "type" to "walk"
            "n" to "four"
        },
        pileObject {
            "n" to 1.0
            "type" to "run"
            "note" to "x"
        },
    )

/** `[1, 3]` for the records id-000001 and id-000003. */
internal fun numbers(records: List<PileRecord>): List<Int> = records.map { numberOf(it.id) }

/** The numbers of the records the rows of a result still are. */
internal fun QueryResult.numbers(): List<Int> = rows.map { numberOf((it["_id"] as PileValue.Text).value) }

private fun numberOf(id: String): Int = id.removePrefix("id-").toInt()

/** The values of one column, row by row; `null` where a row has none. */
internal fun QueryResult.column(name: String): List<PileValue?> = rows.map { it[name] }

internal fun values(vararg values: Any?): List<PileValue> = values.map { PileValue.of(it) }
