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
    fun theTextsThatFunctionsMakeForOneRowCountTogetherAgainstTheLimitOnMemory(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            under.lake.collection("events").putAll(
                List(5) { index ->
                    RecordDraft(
                        "r$index",
                        pileObject {
                            "n" to index
                            "pad" to " " + "x".repeat(299)
                        },
                    )
                },
            )
            val lake = under.lake

            fun columns(
                count: Int,
                text: String,
            ) = "extend " + List(count) { "c$it = $text" }.joinToString()

            // Each text is within the limit. Nothing holds the row, so nothing but the function that makes a text can count it.
            val failure =
                assertFailsWith<LakePileException.LimitExceeded> {
                    lake.query("from events | limit 1 | ${columns(50, "concat(pad, pad, pad)")} | project n = 1")
                }
            assertEquals("The values that the query makes take more than 2000 bytes, together with the rows it holds.", failure.message)
            assertEquals(
                "The limit is the one on what a query holds: queryLimits = QueryLimits(memoryBytes = …), at most 1073741824.",
                failure.hint,
            )
            for (text in listOf("upper(pad)", "lower(pad)", "trim(pad)", "substr(pad, 1)")) {
                assertFailsWith<LakePileException.LimitExceeded>(text) {
                    lake.query("from events | limit 1 | ${columns(50, text)} | project n = 1")
                }
            }
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.query("from events | limit 1 | where " + List(10) { "len(upper(pad)) > $it" }.joinToString(" and "))
            }
            // What is the same for every row is made once, before a row is read, and held until the query ends.
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.query("from nothing | ${columns(50, "concat(:p, :p, :p)")} | project n = 1", "p" to "x".repeat(300))
            }
            assertFailsWith<LakePileException.LimitExceeded> {
                lake.query("from nothing | where ${List(10) { "a == upper(:p)" }.joinToString(" or ")}", "p" to "x".repeat(300))
            }

            // What was made for a row is let go of with the row: five rows make 4500 bytes, one after the other.
            assertEquals(5, lake.query("from events | extend c = concat(pad, pad, pad) | project n").rows.size)
            assertEquals(
                3,
                lake.query("from events | where n < 3 | sort n desc | project n, c = len(concat(pad, pad, pad)) | project n").rows.size,
            )
            // Also behind a stage that gives its rows only after it has read them all, and when nobody takes the rows.
            val large = "where len(concat(:p, :p, typeOf(n))) < 0"
            val text = "x".repeat(400)
            assertEquals(0, lake.query("from events | where n < 3 | sort n desc | $large", "p" to text).rows.size)
            assertEquals(0, lake.query("from events | summarize count() by n | $large", "p" to text).rows.size)
            // What the plan made is held as long as the rows are: each fits, and the two together do not.
            val held = "from events | where n < 3 and pad != concat(:p, :p)"
            assertEquals(3, lake.query("$held | project n", "p" to text).rows.size)
            assertEquals(3, lake.query("from events | where n < 3 | sort n | project n").rows.size)
            assertFailsWith<LakePileException.LimitExceeded> { lake.query("$held | sort n | project n", "p" to text) }
            // A row that is held counts once, with what was made for it.
            assertEquals(1, lake.query("from events | limit 1 | project c = concat(pad, pad, pad, pad)").rows.size)
            assertEquals(1, lake.query("from events | limit 1 | project c = concat(pad, pad, pad, pad) | sort c | project n = 1").rows.size)
            assertEquals(1, lake.query("from events | limit 1 | distinct c = concat(pad, pad, pad, pad) | project n = 1").rows.size)
            // A function that gives back the text it was given makes none.
            assertEquals(1, lake.query("from events | limit 1 | ${columns(50, "substr(pad, 0)")} | project n").rows.size)
            assertEquals(1, lake.query("from events | limit 1 | extend t = trim(pad) | ${columns(50, "trim(t)")} | project n").rows.size)
        }

    @Test
    fun aTextThatAFunctionMakesCountsInBytesAndNotInCharacters(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            // Three texts of 300 euro signs are 900 characters and 2700 bytes.
            val columns = List(3) { "c$it = upper(:p)" }.joinToString()

            assertFailsWith<LakePileException.LimitExceeded> { under.lake.query("from nothing | extend $columns", "p" to "€".repeat(300)) }
            assertEquals(
                0,
                under.lake
                    .query("from nothing | extend $columns", "p" to "x".repeat(300))
                    .rows.size,
            )
        }

    @Test
    fun aTextThatIsNotValidCountsAsWhatItTakes(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            // Half of a surrogate pair has no length in UTF-8. A parameter can hold one.
            val half = "x".repeat(300) + Char(0xD800)
            val columns = List(50) { "c$it = concat(:p, \"y\")" }.joinToString()

            assertFailsWith<LakePileException.LimitExceeded> { under.lake.query("from nothing | extend $columns", "p" to half) }
        }

    @Test
    fun everyKeyOfASortTakesRoomForEveryRow(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 5000)) { under ->
            under.storeMany(10)
            val keys = List(2000) { "a" }.joinToString()

            // The sort keeps a place for each key of each row, also for a field that no row has.
            assertFailsWith<LakePileException.LimitExceeded> { under.lake.query("from events | sort $keys | project n") }
            assertFailsWith<LakePileException.LimitExceeded> { under.lake.query("from events | sort $keys | limit 1 | project n") }
            assertEquals(
                10,
                under.lake
                    .query("from events | sort a, n | project n")
                    .rows.size,
            )
        }

    @Test
    fun aCopyThatADistinctOrASummarizeMakesOfAValueCountsAndAValueThatNeedsNoneIsNotCopied(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 1500)) { under ->
            val lake = under.lake
            lake.collection("whole").add(pileObject { "l" to List(400) { 1 } })
            lake.collection("fractional").add(pileObject { "l" to List(200) { 1.0 } })

            // Both lists are 801 bytes. 1.0 equals 1, so to tell the second from others a copy of it is made with whole numbers.
            for (stage in listOf("distinct l", "summarize count() by l", "summarize countDistinct(l)")) {
                assertEquals(
                    1,
                    lake
                        .query("from whole | $stage | project n = 1")
                        .rows.size,
                    stage,
                )
                assertFailsWith<LakePileException.LimitExceeded>(stage) { lake.query("from fractional | $stage | project n = 1") }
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
    fun everyFunctionThatReadsATextIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // Ten rows with a text of a hundred thousand characters each. The condition holds for none, so nothing else is measured.
            under.storeMany(10, padding = 100_000)
            val conditions =
                listOf(
                    "lower(pad) == 1",
                    "upper(pad) == 1",
                    "trim(pad) == 1",
                    "len(pad) == 1",
                    "substr(pad, 1) == 1",
                    "concat(pad, \"a\") == 1",
                    "pad =~ \"a\"",
                    "pad contains \"a\"",
                    "pad containsCaseSensitive \"a\"",
                    "pad startsWith \"a\"",
                    "pad startsWithCaseSensitive \"a\"",
                    "pad endsWith \"a\"",
                    "pad endsWithCaseSensitive \"a\"",
                    "toInt(pad) == 1",
                    "toFloat(pad) == 1",
                    "time(pad) == 1",
                )
            for (condition in conditions) {
                val failure =
                    assertFailsWith<LakePileException.LimitExceeded>(condition) { under.lake.query("from events | where $condition") }
                assertEquals("The query ran longer than 5s.", failure.message, condition)
            }
            assertEquals(
                0,
                under.lake
                    .query("from events | where typeOf(pad) == \"int\"")
                    .rows.size,
                "what does not read the text costs nothing",
            )
        }

    @Test
    fun everyComparisonIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            under.storeMany(10, padding = 100_000)
            val same = "x".repeat(100_000)
            val other = "x".repeat(99_999) + "y"

            assertRanTooLong(assertFailsWith { under.lake.query("from events | where pad == :p", "p" to other) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where pad != :p", "p" to same) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where pad in :p", "p" to listOf(other)) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where has(:p, pad)", "p" to listOf(other)) })
            // The items of a list count, whatever they hold.
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where n in :p", "p" to List(100_000) { -1 }) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where has(:p, n)", "p" to List(100_000) { -1 }) })
            // Two values that are the same for every row are compared once, before a row is read.
            val never = List(10) { ":p == :q" }.joinToString(" or ")
            assertRanTooLong(assertFailsWith { under.lake.query("from nothing | where $never", "p" to same, "q" to other) })
        }

    @Test
    fun aListOrAnObjectIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // Ten records with the same long list, so that only the first is held: the others are read to tell that they are the same.
            val long = pileObject { "l" to List(100_000) { 1 } }
            under.lake.collection("events").putAll(List(10) { RecordDraft("r$it", long) })

            assertRanTooLong(assertFailsWith { under.lake.query("from events | distinct l") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | distinct _data") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize count() by l") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize countDistinct(l)") })
            // What comparing two of them costs is not known before, so the lake looks at its clock after each.
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where l != l") })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | where not _data == _data") })
        }

    @Test
    fun theIdsThatADeleteWhereFindsCountAgainstTheLimitOnMemory(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2000)) { under ->
            val events = under.lake.collection("events")
            events.putAll(List(10) { RecordDraft("$it" + "x".repeat(249), pileObject { "n" to it }) })

            assertFailsWith<LakePileException.LimitExceeded> { events.deleteWhere("n >= 0") }

            assertEquals(
                10,
                under.lake
                    .collections()
                    .single()
                    .records,
                "nothing is deleted before all are found",
            )
            assertEquals(5, events.deleteWhere("n < 5"))
        }

    @Test
    fun theRowsThatALimitDropsInFrontOfItsOwnAreLetGoOf(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 2600)) { under ->
            // The sort holds five rows, some 2400 bytes. Its limit drops three, and the two it gives are made larger than they were.
            under.storeMany(5, padding = 300)

            assertEquals(
                2,
                under.lake
                    .query("from events | sort n | limit 2 offset 3 | project n, p = concat(pad, pad, pad)")
                    .rows.size,
            )
        }

    @Test
    fun theItemsOfAListOfIdsThatStorageGetsAHintOnAreHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // The collection holds no record: all of the work is in the hints, which are worked out before the first row.
            val ids = List(100_000) { "id-$it" }

            fun conditions(count: Int) = List(count) { "_id in :p" }.joinToString(" and ")
            assertRanTooLong(assertFailsWith { under.lake.query("from nothing | where ${conditions(60)}", "p" to ids) })
            // A set is made of each list, though the one it is compared with has a single id.
            assertRanTooLong(assertFailsWith { under.lake.query("from nothing | where _id == \"id-1\" and ${conditions(10)}", "p" to ids) })
            // Each set after the first is compared with the one before it: the lists alone would be within the time.
            assertRanTooLong(assertFailsWith { under.lake.query("from nothing | where ${conditions(7)}", "p" to ids.take(40_000)) })
            assertEquals(
                0,
                under.lake
                    .query("from nothing | where _id in :p", "p" to ids)
                    .rows.size,
            )
        }

    @Test
    fun measuringTheColumnsOfOneRowIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            under.storeMany(1)
            val long = "x".repeat(100_000)
            val columns = List(20) { "c$it = :p" }.joinToString()

            assertRanTooLong(assertFailsWith { under.lake.query("from events | project $columns", "p" to long) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | extend $columns", "p" to long) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | distinct $columns | project n = 1", "p" to long) })
            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize count() by $columns", "p" to long) })
            val keys = List(20) { "if(n >= 0, :p, 1)" }.joinToString()
            assertRanTooLong(assertFailsWith { under.lake.query("from events | sort $keys | project n", "p" to long) })
        }

    @Test
    fun aRowThatGoesBeyondTheLimitOnMemoryIsNotMeasuredToItsEnd(): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 250_000), timeSource = watchedClock) { under ->
            under.storeMany(1)
            val long = "x".repeat(100_000)

            fun columns(text: String) = List(50) { "c$it = $text" }.joinToString()
            val stages =
                listOf(
                    "project ${columns(":p")}",
                    "extend ${columns(":p")}",
                    "distinct ${columns(":p")} | project n = 1",
                    "summarize count() by ${columns(":p")} | project n = 1",
                    "sort " + List(50) { "if(n >= 0, :p, 1)" }.joinToString() + " | project n",
                )
            for (stage in stages) {
                val readsBefore = watchedClock.reads
                val failure =
                    assertFailsWith<LakePileException.LimitExceeded>(stage) { under.lake.query("from events | $stage", "p" to long) }
                assertEquals("The query holds more than 250000 bytes of rows at one time.", failure.message)
                // Three columns are beyond the limit. The clock is looked at once for each that is read or measured, and not fifty times.
                assertTrue(watchedClock.reads - readsBefore <= 10, "$stage looked at the clock ${watchedClock.reads - readsBefore} times")
            }
        }

    @Test
    fun aValueThatCountDistinctMeasuresIsHeldToTheTimeOfTheQuery(): TestResult =
        slowQueryTest { under ->
            // Four records with a text of their own each: telling them apart reads each once, and holding them measures each once.
            under.lake.collection("events").putAll(
                List(4) { index -> RecordDraft("r$index", pileObject { "pad" to "$index" + "x".repeat(70_000) }) },
            )

            assertRanTooLong(assertFailsWith { under.lake.query("from events | summarize countDistinct(pad)") })
            assertEquals(
                1,
                under.lake
                    .query("from events | limit 2 | summarize countDistinct(pad)")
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
