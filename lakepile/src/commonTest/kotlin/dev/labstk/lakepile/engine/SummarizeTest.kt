package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects what `summarize` and its aggregates give (docs/spec/damql.md §6.3 and §8.1): which
 * rows are one group, in what order the groups come, what each aggregate skips, that a sum of
 * whole numbers is exact or null with a warning, and that groups are held to the limit on memory.
 */
class SummarizeTest {
    @Test
    fun theGroupsComeInTheOrderTheyWereFirstMetWithTheGroupColumnsFirst(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            val perType = under.lake.query("from events | summarize rows = count(), numbers = sum(n) by type")

            assertEquals(listOf("type", "rows", "numbers"), perType.columns)
            assertEquals(
                listOf(
                    pileObject {
                        "type" to "run"
                        "rows" to 3
                        "numbers" to 6.0
                    },
                    pileObject {
                        "type" to "swim"
                        "rows" to 1
                        "numbers" to 1
                    },
                    pileObject {
                        "type" to "walk"
                        "rows" to 1
                        "numbers" to 0
                    },
                ),
                perType.rows,
            )
            assertEquals(
                listOf("type", "rows", "numbers"),
                perType.rows[0]
                    .fields.keys
                    .toList(),
            )
            assertEquals(emptyList(), perType.warnings)
        }

    @Test
    fun twoRowsAreOneGroupWhenTheirValuesAreEqualAndMissingIsNull(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            // Missing and null are one group, reported as null, so every row has the column.
            assertEquals(
                listOf(
                    pileObject {
                        "note" to null
                        "rows" to 4
                    },
                    pileObject {
                        "note" to "x"
                        "rows" to 1
                    },
                ),
                lake.query("from events | summarize rows = count() by note").rows,
            )
            // 1 and 1.0 are one group, reported as the one that was met first.
            assertEquals(
                listOf(
                    pileObject {
                        "n" to 3
                        "rows" to 1
                    },
                    pileObject {
                        "n" to 1
                        "rows" to 2
                    },
                    pileObject {
                        "n" to 2.0
                        "rows" to 1
                    },
                    pileObject {
                        "n" to "four"
                        "rows" to 1
                    },
                ),
                lake.query("from events | summarize rows = count() by n").rows,
            )
            // Several group columns, one of them worked out, and columns named after their expressions.
            val twoColumns = lake.query("from events | summarize count() by type, large = n >= 2")
            assertEquals(listOf("type", "large", "count"), twoColumns.columns)
            assertEquals(
                listOf(
                    pileObject {
                        "type" to "run"
                        "large" to true
                        "count" to 2
                    },
                    pileObject {
                        "type" to "swim"
                        "large" to false
                        "count" to 1
                    },
                    pileObject {
                        "type" to "walk"
                        "large" to false
                        "count" to 1
                    },
                    pileObject {
                        "type" to "run"
                        "large" to false
                        "count" to 1
                    },
                ),
                twoColumns.rows,
            )
        }

    @Test
    fun withoutByThereIsOneRowAlsoWhenNoRowComesIn(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake
            val everything =
                "summarize count(), count(n), sum(n), avg(n), min(n), max(n), countDistinct(n), first(n), last(n), argMax(n, type)"

            val names =
                listOf("count", "count_n", "sum_n", "avg_n", "min_n", "max_n", "countDistinct_n", "first_n", "last_n", "argMax_n_type")
            assertEquals(names, lake.query("from events | $everything").columns)
            val ofNothing = lake.query("from events | where n == -1 | $everything").rows.single()
            assertEquals(
                pileObject {
                    "count" to 0
                    "count_n" to 0
                    "sum_n" to 0
                    "avg_n" to null
                    "min_n" to null
                    "max_n" to null
                    "countDistinct_n" to 0
                    "first_n" to null
                    "last_n" to null
                    "argMax_n_type" to null
                },
                ofNothing,
            )
            assertEquals(names, ofNothing.fields.keys.toList())
            // With a group column and no row there is no group.
            assertEquals(emptyList(), lake.query("from events | where n == -1 | summarize count() by type").rows)
            assertEquals(emptyList(), lake.query("from nothing | summarize count() by type").rows)
            assertEquals(listOf(pileObject { "count" to 0 }), lake.query("from nothing | summarize count()").rows)
        }

    @Test
    fun everyAggregateSkipsNullAndMissingAndSumAndAvgWhatIsNoNumber(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            fun PileValue.Object.of(name: String) = this[name]

            val counted =
                lake
                    .query("from events | summarize rows = count(), notes = count(note), absent = count(absent), numbers = count(n)")
                    .rows
                    .single()
            assertEquals(
                pileObject {
                    "rows" to 5
                    "notes" to 1
                    "absent" to 0
                    "numbers" to 5
                },
                counted,
            )

            // n is 3, 1, 2.0, "four" and 1.0: the text counts for count, min and max, and not for sum and avg.
            val numbers = lake.query("from events | summarize sum(n), avg(n), min(n), max(n), countDistinct(n)").rows.single()
            assertEquals(PileValue.Float(7.0), numbers.of("sum_n"))
            assertEquals(PileValue.Float(1.75), numbers.of("avg_n"))
            assertEquals(PileValue.Int(1), numbers.of("min_n"), "of 1 and 1.0 the first that was met")
            assertEquals(PileValue.Text("four"), numbers.of("max_n"), "a text stands after every number in the order")
            assertEquals(PileValue.Int(4), numbers.of("countDistinct_n"), "1 and 1.0 are the same value")

            val ends = lake.query("from events | summarize first(note), last(note), first(n), last(n), first(absent)").rows.single()
            assertEquals(
                pileObject {
                    "first_note" to "x"
                    "last_note" to "x"
                    "first_n" to 3
                    "last_n" to 1.0
                    "first_absent" to null
                },
                ends,
            )

            val chosen =
                lake
                    .query(
                        "from events | summarize largest = argMax(n, type), smallest = argMin(n, type), " +
                            "noted = argMax(note, n), never = argMax(absent, n), valueless = argMin(n, note), sum(tags), avg(type)",
                    ).rows
                    .single()
            assertEquals(
                pileObject {
                    "largest" to "walk"
                    "smallest" to "swim"
                    "noted" to 1.0
                    "never" to null
                    // The row of the smallest n has a note that is null.
                    "valueless" to null
                    "sum_tags" to 0
                    "avg_type" to null
                },
                chosen,
            )
            // Whole numbers alone give a whole number, and their average is still a fraction.
            assertEquals(
                listOf(
                    pileObject {
                        "sum_n" to 4
                        "avg_n" to 2.0
                    },
                ),
                lake.query("from events | where typeOf(n) == \"int\" | summarize sum(n), avg(n)").rows,
            )
            // An aggregate takes any expression.
            assertEquals(listOf(pileObject { "doubled" to 14.0 }), lake.query("from events | summarize doubled = sum(n * 2)").rows)
        }

    @Test
    fun aSumOfWholeNumbersIsExactInAnyOrderAndNullWithAWarningWhenNoWholeNumberHoldsIt(): TestResult =
        queryTest { under ->
            val largest = Long.MAX_VALUE
            // In this order a running sum of 64 bits would overflow at the second value.
            under.store(
                pileObject {
                    "group" to "fits"
                    "n" to largest
                },
                pileObject {
                    "group" to "fits"
                    "n" to 1
                },
                pileObject {
                    "group" to "fits"
                    "n" to -1
                },
                pileObject {
                    "group" to "over"
                    "n" to largest
                },
                pileObject {
                    "group" to "over"
                    "n" to 1
                },
                pileObject {
                    "group" to "under"
                    "n" to Long.MIN_VALUE
                },
                pileObject {
                    "group" to "under"
                    "n" to -1
                },
                pileObject {
                    "group" to "edge"
                    "n" to Long.MIN_VALUE
                },
                pileObject {
                    "group" to "edge"
                    "n" to largest
                },
                pileObject {
                    "group" to "edge"
                    "n" to largest
                },
                pileObject {
                    "group" to "edge"
                    "n" to Long.MIN_VALUE
                },
            )

            val result = under.lake.query("from events | summarize total = sum(n), average = avg(n) by group")

            assertEquals(
                listOf(
                    pileObject {
                        "group" to "fits"
                        "total" to largest
                        "average" to largest.toDouble() / 3
                    },
                    pileObject {
                        "group" to "over"
                        "total" to null
                        "average" to 4.611686018427388E18
                    },
                    pileObject {
                        "group" to "under"
                        "total" to null
                        "average" to -4.611686018427388E18
                    },
                    pileObject {
                        "group" to "edge"
                        "total" to -2
                        "average" to -0.5
                    },
                ),
                result.rows,
            )
            val warning = result.warnings.single()
            assertEquals("sum_too_large", warning.code)
            assertEquals(Diagnostic.Severity.Warning, warning.severity)
            assertEquals(
                "The column 'total' is too large for a whole number in 2 groups, and is null there in the summarize stage, " +
                    "at line 1, column 33.",
                warning.message,
            )
            assertEquals("A whole number has 64 bits. For an approximate total, add fractional numbers: sum(toFloat(x)).", warning.hint)
            assertEquals(32, warning.start)
            // The approximate total that the hint names.
            assertEquals(
                listOf(pileObject { "total" to 9.223372036854775807E18 }),
                under.lake.query("from events | where group == \"over\" | summarize total = sum(toFloat(n))").rows,
            )
            // An explanation carries the warning too, and a query built in Kotlin gets it without a place in a text.
            assertEquals(
                listOf("sum_too_large"),
                under.lake
                    .explain("from events | summarize sum(n) by group")
                    .warnings
                    .map { it.code },
            )
            val built =
                under.lake.query(
                    query("events") {
                        summarize {
                            "total" to sum(field("n"))
                            by("group" to field("group"))
                        }
                    },
                )
            assertEquals(
                "The column 'total' is too large for a whole number in 2 groups, and is null there in the summarize stage (stage 1).",
                built.warnings.single().message,
            )
        }

    @Test
    fun aSumWithAFractionalNumberIsAFractionalNumberAndNullWithAWarningWhenItIsNotFinite(): TestResult =
        queryTest { under ->
            under.store(
                pileObject {
                    "group" to "mixed"
                    "n" to 1
                },
                pileObject {
                    "group" to "mixed"
                    "n" to 0.5
                },
                pileObject {
                    "group" to "mixed"
                    "n" to 2
                },
                pileObject {
                    "group" to "huge"
                    "n" to 1.7e308
                },
                pileObject {
                    "group" to "huge"
                    "n" to 1.7e308
                },
                // The whole numbers of this group fit no Int, and its sum is a Float all the same.
                pileObject {
                    "group" to "wide"
                    "n" to Long.MAX_VALUE
                },
                pileObject {
                    "group" to "wide"
                    "n" to Long.MAX_VALUE
                },
                pileObject {
                    "group" to "wide"
                    "n" to 0.5
                },
            )

            val result = under.lake.query("from events | summarize sum(n), avg(n) by group")

            assertEquals(
                listOf(
                    pileObject {
                        "group" to "mixed"
                        "sum_n" to 3.5
                        "avg_n" to 3.5 / 3
                    },
                    pileObject {
                        "group" to "huge"
                        "sum_n" to null
                        "avg_n" to null
                    },
                    pileObject {
                        "group" to "wide"
                        "sum_n" to 1.8446744073709552E19
                        "avg_n" to 1.8446744073709552E19 / 3
                    },
                ),
                result.rows,
            )
            assertEquals(listOf("sum_too_large", "sum_too_large"), result.warnings.map { it.code })
            assertEquals(
                "The column 'sum_n' is too large for a fractional number in 1 group, and is null there in the summarize stage, " +
                    "at line 1, column 25.",
                result.warnings[0].message,
            )
            assertEquals("A fractional number goes up to about 1.8e308.", result.warnings[0].hint)
            assertEquals(
                "The column 'avg_n' is too large for a fractional number in 1 group, and is null there in the summarize stage, " +
                    "at line 1, column 33.",
                result.warnings[1].message,
            )
        }

    @Test
    fun theStagesAfterASummarizeSeeItsColumns(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val busiest =
                lake.query("from events | summarize rows = count() by type | sort rows desc | limit 1 | extend share = rows / 5")
            assertEquals(listOf("type", "rows", "share"), busiest.columns)
            assertEquals(
                listOf(
                    pileObject {
                        "type" to "run"
                        "rows" to 3
                        "share" to 0.6
                    },
                ),
                busiest.rows,
            )
            // A summarize of a summarize.
            assertEquals(
                listOf(
                    pileObject {
                        "kinds" to 3
                        "most" to 3
                    },
                ),
                lake.query("from events | summarize rows = count() by type | summarize kinds = count(), most = max(rows)").rows,
            )
            // Records are not kept, and an aggregate stands nowhere else.
            assertEquals(
                "not_record_preserving",
                assertFailsWith<LakePileException.InvalidQuery> { lake.collection("events").find("summarize count()") }
                    .diagnostics
                    .single()
                    .code,
            )
            assertEquals(
                "misplaced_aggregate",
                assertFailsWith<LakePileException.InvalidQuery> { lake.query("from events | where count() > 1") }
                    .diagnostics
                    .single()
                    .code,
            )
        }

    @Test
    fun explainShowsASummarizeAsAStepAndACountedComparisonInsideAnAggregate(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            val explanation = under.lake.explain("from events | where type != \"walk\" | summarize late = count(n > \"a\") by type")

            assertEquals(
                listOf(ExplainStep.Kind.Read, ExplainStep.Kind.Where, ExplainStep.Kind.Summarize),
                explanation.steps.map { it.kind },
            )
            val step = explanation.steps[2]
            assertEquals("summarize late = count(n > \"a\") by type", step.damql)
            assertEquals(4L, step.rowsIn)
            assertEquals(2L, step.rowsOut)
            // The comparison inside the aggregate is counted and warned of like any other.
            val warning = explanation.warnings.single()
            assertEquals("kind_mismatch", warning.code)
            assertEquals(
                "The comparison n > :literal1 was true for no row: in 2 rows it compared an int with a text in the summarize stage, " +
                    "at line 1, column 63.",
                warning.message,
            )
        }

    /** A lake whose queries hold 4000 bytes at most, with eighty records: `n` from 0 to 79, `half` 0 or 1, and `word`, some 203 bytes as JSON. */
    private fun smallMemoryTest(test: suspend TestScope.(LakePile) -> Unit): TestResult =
        queryTest(queryLimits = QueryLimits(memoryBytes = 4000)) { under ->
            under.store(
                *Array(80) {
                    pileObject {
                        "n" to it
                        "half" to it % 2
                        "word" to "w".repeat(200) + it
                    }
                },
            )
            test(under.lake)
        }

    private suspend fun LakePile.assertHoldsTooMuch(damql: String) {
        val failure = assertFailsWith<LakePileException.LimitExceeded>(damql) { query(damql) }
        assertEquals("The query holds more than 4000 bytes of rows at one time.", failure.message, damql)
    }

    @Test
    fun aSummarizeWithTooManyGroupsIsEndedByTheLimitOnMemory(): TestResult =
        smallMemoryTest { lake ->
            // Two groups are small. Eighty groups of a number each count 64 bytes and their aggregate 32: 7680 bytes and more.
            assertEquals(2, lake.query("from events | summarize count() by half").rows.size)
            lake.assertHoldsTooMuch("from events | summarize count() by n | limit 1")
            // A distinct counts the same 64 bytes for each row it remembers.
            lake.assertHoldsTooMuch("from events | distinct n | summarize count()")
            assertEquals(listOf(pileObject { "count" to 2 }), lake.query("from events | distinct half | summarize count()").rows)
        }

    @Test
    fun theValuesOfAGroupCountAgainstTheLimitOnMemory(): TestResult =
        smallMemoryTest { lake ->
            // Fourteen groups at 96 bytes fit. With a key of 203 bytes each they do not.
            assertEquals(14, lake.query("from events | where n < 14 | summarize count() by n").rows.size)
            lake.assertHoldsTooMuch("from events | where n < 14 | summarize count() by word | limit 1")
        }

    @Test
    fun eachAggregateOfAGroupCountsAgainstTheLimitOnMemory(): TestResult =
        smallMemoryTest { lake ->
            // Twenty-one groups at 64 bytes fit. With four aggregates of 32 bytes in each they do not.
            assertEquals(21, lake.query("from events | where n < 21 | summarize count() by n").rows.size)
            lake.assertHoldsTooMuch("from events | where n < 21 | summarize count(), count(n), sum(n), avg(n) by n | limit 1")
        }

    @Test
    fun theValueAnAggregateHoldsCountsAgainstTheLimitOnMemory(): TestResult =
        smallMemoryTest { lake ->
            // Fourteen groups with one aggregate fit, and the fourteen values of 203 bytes that they hold do not.
            for (aggregate in listOf(
                "min(word)",
                "max(word)",
                "first(word)",
                "last(word)",
                "argMax(n, word)",
                "argMin(n, word)",
                "argMax(word, n)",
            )) {
                lake.assertHoldsTooMuch("from events | where n < 14 | summarize $aggregate by n | limit 1")
            }
            // Each holds one value at a time, however many rows it sees.
            assertEquals(
                1,
                lake.query("from events | summarize min(word), max(word), first(word), last(word), argMax(n, word)").rows.size,
            )
        }

    @Test
    fun theDifferentValuesOfACountDistinctCountAgainstTheLimitOnMemory(): TestResult =
        smallMemoryTest { lake ->
            // Each counts 64 bytes besides itself: eighty small values are too many, and so are fifteen of 203 bytes.
            lake.assertHoldsTooMuch("from events | summarize countDistinct(n)")
            assertEquals(1, lake.query("from events | where n < 15 | summarize countDistinct(n)").rows.size)
            lake.assertHoldsTooMuch("from events | where n < 15 | summarize countDistinct(word)")
            assertEquals(listOf(pileObject { "kinds" to 2 }), lake.query("from events | summarize kinds = countDistinct(half)").rows)
        }

    @Test
    fun aGroupIsLetGoOfWithWhatItsAggregatesHoldWhenItsRowIsHandedOn(): TestResult =
        smallMemoryTest { lake ->
            // The groups take nearly all there is, and their rows fit only in the place of the groups.
            assertEquals(40, lake.query("from events | where n < 40 | summarize rows = count() by n").rows.size)
            // Here most of it is what max holds.
            assertEquals(12, lake.query("from events | where n < 12 | summarize longest = max(word) by n").rows.size)
        }

    @Test
    fun theWarningsOfComparisonsComeBeforeThoseOfSums(): TestResult =
        queryTest { under ->
            under.store(pileObject { "n" to Long.MAX_VALUE }, pileObject { "n" to Long.MAX_VALUE })

            fun comparisons(count: Int) = List(count) { "c$it = n < \"a\"" }.joinToString()

            val both = under.lake.query("from events | extend ${comparisons(1)} | summarize sum(n)")
            assertEquals(listOf("kind_mismatch", "sum_too_large"), both.warnings.map { it.code })

            // There is room for a hundred: the ninety-nine comparisons, and the first of the two sums.
            val many = under.lake.query("from events | extend ${comparisons(99)} | summarize one = sum(n), two = sum(n)")
            assertEquals(100, many.warnings.size)
            assertEquals(List(99) { "kind_mismatch" } + "sum_too_large", many.warnings.map { it.code })
            assertTrue("'one'" in many.warnings.last().message)
        }
}
