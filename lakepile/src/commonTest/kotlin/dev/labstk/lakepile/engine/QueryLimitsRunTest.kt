package dev.labstk.lakepile.engine

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.LakeUnderTest
import dev.labstk.lakepile.testkit.SteppingTimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Protects the limits on running a query (docs/spec/damql.md §8.4): going beyond any of them
 * ends the query with `limit_exceeded` and a hint, and gives nothing. No query can take a lake
 * down by what it asks for.
 */
class QueryLimitsRunTest {
    /** Stores [count] records in one batch: `n` counts up from 0, and `pad` is a text of [padding] characters. */
    private suspend fun LakeUnderTest.storeMany(
        count: Int,
        padding: Int = 0,
    ) {
        val drafts =
            List(count) {
                RecordDraft(
                    "r" + it.toString().padStart(5, '0'),
                    pileObject {
                        "n" to it
                        "pad" to "x".repeat(padding)
                    },
                )
            }
        lake.collection("events").putAll(drafts)
    }

    @Test
    fun aQueryThatReadsMoreRowsThanTheLimitFails(): TestResult =
        queryTest(queryLimits = QueryLimits(rowsScanned = 10)) { under ->
            under.storeMany(11)
            val lake = under.lake

            val failure = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | where n < 0") }

            assertEquals("The query read more than 10 rows.", failure.message)
            assertEquals(
                "Narrow it with a condition on _ingestedAt or _id, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(rowsScanned = …), at most 1000000000000.",
                failure.hint,
            )
            assertFailsWith<LakePileException.LimitExceeded> { lake.explain("from events") }
            assertFailsWith<LakePileException.LimitExceeded> { lake.collection("events").find("where n < 0") }
            // A query that stops reading in time is within the limit, and so is one that reads exactly as many rows.
            assertEquals(3, lake.query("from events | limit 3").rows.size)
            lake.collection("events").delete("r00010")
            assertEquals(0, lake.query("from events | where n < 0").rows.size)
        }

    @Test
    fun aQueryThatGivesMoreRowsThanTheLimitFailsAndGivesNone(): TestResult =
        queryTest(queryLimits = QueryLimits(rowsReturned = 3)) { under ->
            under.storeMany(4)
            val lake = under.lake

            val failure = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events") }

            assertEquals("The query gives more than 3 rows.", failure.message)
            assertEquals(
                "Add a limit stage to the query, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(rowsReturned = …), at most 1000000.",
                failure.hint,
            )
            val records = assertFailsWith<LakePileException.LimitExceeded> { lake.collection("events").find() }
            assertEquals("The query gives more than 3 records.", records.message)
            assertEquals(3, lake.query("from events | limit 3").rows.size)
            assertEquals(3, lake.collection("events").find("limit 3").size)
            // An explanation gives no rows, so it is not held to the number of them.
            assertEquals(4, lake.explain("from events").statistics.rowsReturned)
        }

    @Test
    fun aQueryThatHoldsMoreDataThanTheLimitFails(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            // Each record counts for some 480 bytes: its content, its id, its names and times.
            under.storeMany(10, padding = 300)
            val lake = under.lake

            val sorted = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | sort n desc | project n") }
            assertEquals("The query holds more than 2000 bytes of rows at one time.", sorted.message)
            assertEquals(
                "Put a limit directly after the sort, keep fewer columns with project, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(memoryBytes = …), at most 1073741824.",
                sorted.hint,
            )
            // The rows of a result are held too.
            assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events") }
            assertFailsWith<LakePileException.LimitExceeded> { lake.collection("events").find() }
            assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | distinct big = concat(pad, _id) | project n = 1") }
            // A sort with a limit behind it holds only the rows it gives, and small rows are no burden.
            assertEquals(2, lake.query("from events | sort n desc | limit 2").rows.size)
            assertEquals(10, lake.query("from events | project n | sort n desc").rows.size)
            assertEquals(1, lake.query("from events | distinct large = n >= 0").rows.size)
            // What a sort hands on it no longer holds: three rows fit once, and would not fit twice.
            lake.collection("events").deleteWhere("n >= 3")
            assertEquals(3, lake.query("from events | sort n desc").rows.size)
        }

    @Test
    fun theKeysASortWorksOutCountAsDataItHolds(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 20_000)) { under ->
            // Ten small rows, some 3000 bytes together. A key of 3000 characters for each is more than the limit.
            under.storeMany(10, padding = 100)
            val lake = under.lake
            val longKey = "concat(" + List(30) { "pad" }.joinToString() + ")"

            val sorted = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | sort $longKey desc | project n") }
            assertEquals("The query holds more than 20000 bytes of rows at one time.", sorted.message)
            // A limit behind the sort that keeps more rows than fit does not help.
            assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | sort $longKey desc | limit 8 | project n") }
            assertFailsWith<LakePileException.LimitExceeded> { lake.collection("events").find("sort $longKey desc") }

            // A limit that keeps few rows holds few keys. A key that is a field of the row is held by the row already,
            // and one that is the same for every row is held once.
            assertEquals(2, lake.query("from events | sort $longKey desc | limit 2 | project n").rows.size)
            assertEquals(10, lake.query("from events | sort pad, n desc | project n").rows.size)
            assertEquals(10, lake.query("from events | sort :long, n desc | project n", "long" to "x".repeat(3000)).rows.size)
            // What a sort hands on it no longer holds, its keys included: this query sorts twice.
            assertEquals(5, lake.query("from events | where n < 5 | sort $longKey | sort $longKey desc | project n").rows.size)
        }

    @Test
    fun aResultCarriesAHundredWarningsAtMost(): TestResult =
        queryTest { under ->
            under.storeMany(3)
            // A hundred and fifty comparisons of a number with a text, none of which is ever true.
            val never = "extend " + List(150) { "c$it = n < \"a\"" }.joinToString() + " | project n"

            val result = under.lake.query("from events | $never")

            assertEquals(100, result.warnings.size)
            assertEquals(150, result.statistics.kindMismatches.size, "the statistics still have every comparison")
            assertEquals(
                100,
                under.lake
                    .explain("from events | $never")
                    .warnings.size,
            )
        }

    @Test
    fun aTextThatAQueryMakesCannotGrowBeyondTheLimitOnMemory(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            under.storeMany(2, padding = 300)
            val lake = under.lake
            // Each stage doubles the text: sixty-four of them would make more than any machine holds, in one row.
            val doubling = List(8) { "extend pad = concat(pad, pad)" }.joinToString(" | ")

            val failure = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | $doubling | project n") }

            assertEquals("A text that concat makes takes more than 2000 bytes.", failure.message)
            assertEquals(
                "The limit is the one on what a query holds: queryLimits = QueryLimits(memoryBytes = …), at most 1073741824.",
                failure.hint,
            )
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.collection("events").find("where len(concat(pad, pad, pad, pad, pad, pad, pad)) > 0")
            }
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.collection("events").deleteWhere("concat(pad, pad, pad, pad, pad, pad, pad) == \"x\"")
            }
            assertEquals(2, lake.query("from events | extend twice = concat(pad, pad) | project n, size = len(twice)").rows.size)
            // The limit is in bytes, as the message says: a hundred euro signs are three hundred bytes.
            val euros = "€".repeat(100)
            val six = lake.query("from events | project size = len(concat(:t, :t, :t, :t, :t, :t))", "t" to euros)
            assertEquals(PileValue.Int(600), six.rows.first()["size"])
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.query("from events | project size = len(concat(:t, :t, :t, :t, :t, :t, :t))", "t" to euros)
            }
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.query("from events | project size = len(concat(pad, :t, :t, :t, :t, :t, :t))", "t" to euros)
            }
        }

    @Test
    fun aQueryThatRunsLongerThanTheLimitFails(): TestResult =
        // A clock that moves a second each time the lake looks at it.
        queryTest(queryLimits = QueryLimits(runTime = 5.seconds), timeSource = SteppingTimeSource(step = 1.seconds)) { under ->
            under.storeMany(2000)
            val lake = under.lake

            val failure = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | where n < 0") }

            assertEquals("The query ran longer than 5s.", failure.message)
            assertEquals(
                "Narrow it, or raise the limit where the lake is opened: queryLimits = QueryLimits(runTime = …), at most 1h.",
                failure.hint,
            )
            // A query that reads little is done before the clock is looked at often enough.
            assertEquals(10, lake.query("from events | limit 10").rows.size)
        }

    /** A lake whose clock moves a second each time the lake looks at it, and whose queries may run five. */
    private fun slowQueryTest(test: suspend TestScope.(LakeUnderTest) -> Unit): TestResult =
        queryTest(queryLimits = QueryLimits(runTime = 5.seconds), timeSource = SteppingTimeSource(step = 1.seconds), test = test)

    private fun assertRanTooLong(failure: LakePileException.LimitExceeded) = assertEquals("The query ran longer than 5s.", failure.message)

    @Test
    fun aQueryThatIsDearInsideAFewRowsIsHeldToItsTime(): TestResult =
        slowQueryTest { under ->
            // Ten rows are far fewer than the lake reads between two looks at its clock: the work is in the text of each.
            under.storeMany(10, padding = 100_000)

            assertRanTooLong(assertFailsWith { under.lake.query("from events | where pad like :q", "q" to "*y") })
            assertRanTooLong(assertFailsWith { under.lake.collection("events").find("where pad like :q", "q" to "*y") })
            assertRanTooLong(assertFailsWith { under.lake.collection("events").deleteWhere("pad like :q", "q" to "*y") })
            assertEquals(
                10,
                under.lake
                    .query("from events | where n >= 0 | project n")
                    .rows.size,
            )
        }

    @Test
    fun anAggregateThatTakesALongValueInEveryRowIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // To count a value it holds, an aggregate reads it once. In these, every row brings a value to hold.
            under.storeMany(10, padding = 100_000)
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize last(pad)") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize argMax(n, pad)") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | sort n desc | summarize argMin(n, pad)") })
            // One that keeps the value of the first row reads no other.
            assertEquals(
                1,
                under.lake
                    .query("from events | summarize first(pad)")
                    .rows.size,
            )

            // The records need not be large: the value can be a parameter.
            under.lake.collection("small").putAll(List(10) { RecordDraft("r$it", pileObject { "n" to it }) })
            assertRanTooLong(
                assertFailsWith { under.lake.query("from small | summarize last(:p)", "p" to "x".repeat(100_000)) },
            )
        }

    @Test
    fun theValuesASummarizeGroupsComparesAndTellsApartAreHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // The text is the same in every record, so there is one group, max takes a value once, and countDistinct holds one:
            // what is left is reading the text in each of the ten rows.
            under.storeMany(10, padding = 100_000)

            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize count() by pad") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize max(pad)") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize countDistinct(pad)") })
        }

    @Test
    fun whatIsWorkedOutBeforeARowIsReadIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            val long = "x".repeat(200_000)

            // The collection holds no record: both sides of each like are parameters, the same for every row.
            assertRanTooLong(
                assertFailsWith {
                    under.lake.query(
                        "from nothing | where :p like :q or :p like :q or :p like :q",
                        "p" to long,
                        "q" to "*y",
                    )
                },
            )
            assertRanTooLong(
                assertFailsWith {
                    under.lake.collection("nothing").deleteWhere(":p like :q or :p like :q or :p like :q", "p" to long, "q" to "*y")
                },
            )
            assertEquals(
                0,
                under.lake
                    .query("from nothing | where :p like :q", "p" to "x", "q" to "*y")
                    .rows.size,
            )
        }

    @Test
    fun theComparisonsOfASortAreHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // Two hundred rows, sorted by a text of a thousand characters that is the same in all: each comparison reads it to its
            // end, once for each key. Reading and measuring the rows takes a fifth of that, and fits.
            under.storeMany(200, padding = 1000)
            val keys = List(5) { "pad" }.joinToString()

            assertRanTooLong(assertFailsWith { under.lake.query("from events | sort $keys | project n") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | sort $keys | limit 150 | project n") })
            assertEquals(
                200,
                under.lake
                    .query("from events | sort n desc | project n")
                    .rows.size,
            )
        }

    @Test
    fun measuringWhatASortAndAResultHoldIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // Ten small records in which n counts up, so that every row is better than the one a limit of 1 holds.
            under.storeMany(10)
            val long = "x".repeat(100_000)

            // A key that is worked out for a row is measured, though no comparison ever gets to it.
            assertRanTooLong(
                assertFailsWith { under.lake.query("from events | sort n desc, if(n >= 0, :p, 1) | limit 1 | project n", "p" to long) },
            )
            // A row that a sort takes to hold is measured, and so is a row of the result.
            assertRanTooLong(
                assertFailsWith { under.lake.query("from events | project n, p = :p | sort n desc | limit 1 | project n", "p" to long) },
            )
            assertRanTooLong(
                assertFailsWith { under.lake.query("from events | project n, p = :p | sort n desc | limit 10 | project n", "p" to long) },
            )
            assertRanTooLong(
                assertFailsWith { under.lake.query("from events | project n, p = :p | sort n desc | project n", "p" to long) },
            )
            assertRanTooLong(assertFailsWith { under.lake.query("from events | project p = :p", "p" to long) })
            assertEquals(
                1,
                under.lake
                    .query("from events | project p = :p | limit 1", "p" to long)
                    .rows.size,
            )
        }

    @Test
    fun anExtendOfManyColumnsCopiesWhatARowHadOnceAndNotOnceForEachColumn(): TestResult =
        slowQueryTest { under ->
            under.storeMany(10)
            val columns = List(1000) { "c$it = 1" }.joinToString()

            // What a row copies is work. Copied once for each column, ten rows would be five million units, and the time would be up.
            assertEquals(
                10,
                under.lake
                    .query("from events | extend $columns")
                    .rows.size,
            )
            assertEquals(
                10,
                under.lake
                    .query("from events | project n | extend $columns")
                    .rows.size,
            )
            // Each column still sees the ones before it, and one whose value is missing is taken away.
            val row =
                under.lake
                    .query("from events | extend a = 1, b = a + 1, c = b + 1, pad = nothing | limit 1")
                    .rows
                    .single()
            assertEquals(PileValue.Int(2), row["b"])
            assertEquals(PileValue.Int(3), row["c"])
            assertFalse("pad" in row.fields)
        }

    /** The clock of the test below, which has to reach it from inside the lake's run. */
    private val watchedClock = SteppingTimeSource()

    @Test
    fun aCallThatIsCancelledEndsItsQueryAtTheNextLook(): TestResult =
        cancelledAtTheFirstLook("from events | where pad like :q", "q" to "*y")

    @Test
    fun aCallThatIsCancelledEndsASummarizeThatTakesLongValuesAtTheNextLook(): TestResult =
        // The text is in no row of the result, so nothing but the aggregate reads it.
        cancelledAtTheFirstLook("from events | summarize held = last(pad) | project done = 1")

    private fun cancelledAtTheFirstLook(
        damql: String,
        vararg params: Pair<String, Any?>,
    ): TestResult =
        queryTest(timeSource = watchedClock) { under ->
            // Ten rows with a long text: the lake looks at its clock, and at its caller, inside the first of them.
            under.storeMany(10, padding = 100_000)
            var finished = false
            // A clock of this kind reads itself once more the first time it is used; that is done here, so that it does not count below.
            watchedClock.markNow()
            val readsBefore = watchedClock.reads

            val call =
                launch {
                    val me = checkNotNull(coroutineContext[Job])
                    // The lake looks at its clock when it starts, and then while it works: cancel at the first such look.
                    watchedClock.onRead = { if (watchedClock.reads == readsBefore + 2) me.cancel() }
                    under.lake.query(damql, *params)
                    finished = true
                }
            call.join()

            assertTrue(call.isCancelled)
            assertFalse(finished)
            assertEquals(readsBefore + 2, watchedClock.reads, "the query read no further")
            watchedClock.onRead = {}
        }

    @Test
    fun theLimitsOfALakeAreTheOnesItWasOpenedWithAndItReportsThem(): TestResult =
        queryTest(queryLimits = QueryLimits(rowsReturned = 7, textBytes = 20)) { under ->
            assertEquals(QueryLimits(rowsReturned = 7, textBytes = 20), under.lake.info().queryLimits)
            val tooLong = assertFailsWith<LakePileException.LimitExceeded> { under.lake.query("from events | where n > 100") }
            assertEquals("query_too_long", tooLong.diagnostics.single().code)
        }
}
