package dev.labstk.lakepile.engine

import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.ExplainStep.Kind.Extend
import dev.labstk.lakepile.ExplainStep.Kind.Limit
import dev.labstk.lakepile.ExplainStep.Kind.Project
import dev.labstk.lakepile.ExplainStep.Kind.Read
import dev.labstk.lakepile.ExplainStep.Kind.Sort
import dev.labstk.lakepile.ExplainStep.Kind.Top
import dev.labstk.lakepile.ExplainStep.Kind.Where
import dev.labstk.lakepile.QueryExplanation
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.explain
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Protects what `explain` shows (docs/spec/damql.md §8.5), and through it what a lake does to
 * answer sooner: each such step is seen in the steps and in the number of rows read, and none
 * of them changes the rows of a result.
 */
class ExplainTest {
    private fun QueryExplanation.kinds(): List<ExplainStep.Kind> = steps.map { it.kind }

    @Test
    fun anExplanationHasTheStepsOfTheQueryWithTheRowsThatWentThroughEach(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            val explanation = under.lake.explain("from events | where type == :type | extend double = n * 2 | sort n desc", "type" to "run")

            assertEquals(listOf(Read, Where, Extend, Sort), explanation.kinds())
            assertEquals(
                listOf("from events", "where type == :type", "extend double = n * 2", "sort n desc"),
                explanation.steps.map { it.damql },
            )
            assertEquals(listOf(null, 5L, 3L, 3L), explanation.steps.map { it.rowsIn })
            assertEquals(listOf(5L, 3L, 3L, 3L), explanation.steps.map { it.rowsOut })
            assertEquals(5, explanation.statistics.rowsScanned)
            assertEquals(3, explanation.statistics.rowsReturned)
            assertEquals(
                """
                from events
                | where type == :type
                | extend double = n * 2
                | sort n desc

                1. from events, in the order of arrival; a hint for storage on type: 5 rows
                2. where type == :type: 5 rows in, 3 out
                3. extend double = n * 2: 3 rows in, 3 out
                4. sort n desc: 3 rows in, 3 out

                Rows read: 5. Rows returned: 3.
                """.trimIndent(),
                explanation.text,
            )
            assertEquals("QueryExplanation(Read 5, Where 3, Extend 3, Sort 3)", explanation.toString())
        }

    @Test
    fun aSortWithALimitBehindItIsOneStepThatHoldsOnlyWhatItGives(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val top = lake.explain("from events | sort n desc | limit 2")
            assertEquals(listOf(Read, Top), top.kinds())
            assertEquals("sort n desc | limit 2", top.steps[1].damql)
            assertEquals("as one step that holds 2 rows at most", top.steps[1].note)
            assertEquals(5L, top.steps[1].rowsIn)
            assertEquals(2L, top.steps[1].rowsOut)
            assertEquals(listOf(4, 1), lake.query("from events | sort n desc | limit 2").numbers())
            // The rows it drops in front are held too, and equal rows stay in the order of arrival.
            assertEquals(
                "as one step that holds 3 rows at most",
                lake.explain("from events | sort n desc | limit 2 offset 1").steps[1].note,
            )
            assertEquals(listOf(1, 3), lake.query("from events | sort n desc | limit 2 offset 1").numbers())
            assertEquals(listOf(2, 5, 3), lake.query("from events | sort n | limit 3").numbers())
            assertEquals(listOf(3, 2, 5), lake.query("from events | sort n desc | limit 3 offset 2").numbers())
            assertEquals(emptyList(), lake.query("from events | sort n | limit 0").numbers())
        }

    @Test
    fun aLimitMovesInFrontOfAStageThatKeepsEveryRowAndTheLakeStopsReading(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val moved = lake.explain("from events | extend x = n | limit 2")
            assertEquals(listOf(Read, Limit, Extend), moved.kinds())
            assertEquals(2L, moved.steps[2].rowsIn)
            assertEquals(2, moved.statistics.rowsScanned)

            assertEquals(listOf(Read, Top, Project), lake.explain("from events | sort n | project n | limit 2").kinds())
            assertEquals(
                listOf(Read, Limit, Extend, Project),
                lake.explain("from events | extend x = n | project x | limit 1 offset 1").kinds(),
            )

            // A limit behind a where stops the reading as soon as it has its rows.
            val stopped = lake.explain("from events | where type == \"run\" | limit 2")
            assertEquals(listOf(Read, Where, Limit), stopped.kinds())
            assertEquals(3, stopped.statistics.rowsScanned)
            // A where does not keep every row, so no limit moves in front of it.
            assertEquals(listOf(Read, Limit, Where), lake.explain("from events | limit 2 | where type == \"run\"").kinds())
        }

    @Test
    fun aSortByArrivalIsReadInThatOrderAndStopsAsSoonAsItsLimitHasItsRows(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val newest = lake.explain("from events | sort _ingestedAt desc | limit 2")
            assertEquals(listOf(Read, Limit), newest.kinds())
            assertEquals("from the last arrival back", newest.steps[0].note)
            assertEquals(2, newest.statistics.rowsScanned)
            assertEquals(listOf(5, 4), lake.query("from events | sort _ingestedAt desc | limit 2").numbers())
            assertEquals(
                """
                from events
                | sort _ingestedAt desc
                | limit 2

                1. from events, from the last arrival back: 2 rows
                2. limit 2: 2 rows in, 2 out

                Rows read: 2. Rows returned: 2.
                """.trimIndent(),
                newest.text,
            )

            val newestRun = lake.explain("from events | where type == \"run\" | sort _ingestedAt desc | limit 1")
            assertEquals(listOf(Read, Where, Limit), newestRun.kinds())
            assertEquals(1, newestRun.statistics.rowsScanned)

            val oldest = lake.explain("from events | sort _ingestedAt | limit 2")
            assertEquals(listOf(Read, Limit), oldest.kinds())
            assertEquals("in the order of arrival", oldest.steps[0].note)
            assertEquals(2, oldest.statistics.rowsScanned)

            // Only that one key, and only on rows that are still the records as they were read.
            assertEquals(listOf(Read, Top), lake.explain("from events | sort _ingestedAt desc, n | limit 2").kinds())
            assertEquals(
                listOf(Read, Extend, Top),
                lake.explain("from events | extend _ingestedAt = n | sort _ingestedAt desc | limit 2").kinds(),
            )
            assertEquals(listOf(Read, Top), lake.explain("from events | sort _createdAt desc | limit 2").kinds())
        }

    @Test
    fun recordsThatArrivedTogetherComeTheSameWayWhetherTheLakeSortsThemOrReadsThemBackwards(): TestResult =
        queryTest { under ->
            val events = under.lake.collection("events")
            for (batch in listOf(listOf("b", "a", "c"), listOf("e", "d"), listOf("f"))) {
                events.putAll(batch.map { RecordDraft(it, pileObject { "n" to 1 }) })
                under.clock.advance(1.seconds)
            }
            val read =
                under.lake
                    .query("from events | sort _ingestedAt desc | limit 4")
                    .rows
                    .map { it["_id"] }

            (under.lake as LocalLakePile).rewrites = false
            val sorted =
                under.lake
                    .query("from events | sort _ingestedAt desc | limit 4")
                    .rows
                    .map { it["_id"] }

            assertEquals(values("f", "d", "e", "a"), read)
            assertEquals(sorted, read)
        }

    @Test
    fun theLakeTellsItsStorageWhatTheFirstConditionsAskFor(): TestResult =
        queryTest { under ->
            val start = under.clock.time
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val byId = lake.explain("from events | where _id == \"id-000002\"")
            assertEquals("in the order of arrival; a hint for storage on _id", byId.steps[0].note)
            assertEquals(1, byId.statistics.rowsScanned)
            assertEquals(
                2,
                lake
                    .explain(
                        "from events | where _id in [\"id-000001\", \"id-000003\", \"nobody\"] and type == \"run\"",
                    ).statistics.rowsScanned,
            )
            assertEquals(
                1,
                lake
                    .explain(
                        "from events | where _id in :ids | where _id == :id",
                        "ids" to listOf("id-000004", "id-000005"),
                        "id" to "id-000005",
                    ).statistics.rowsScanned,
            )

            val since = lake.explain("from events | where _createdAt >= :since and type == \"run\"", "since" to start + 3.seconds)
            assertEquals("in the order of arrival; hints for storage on _createdAt, type", since.steps[0].note)
            assertEquals(2, since.statistics.rowsScanned)
            assertEquals(1L, since.steps[1].rowsOut)
            assertEquals(
                3,
                lake
                    .explain(
                        "from events | where _ingestedAt < :before and _ingestedAt > :after",
                        "before" to start + 4.seconds,
                        "after" to start,
                    ).statistics.rowsScanned,
            )
            assertEquals(1, lake.explain("from events | where :at == _createdAt", "at" to start + 2.seconds).statistics.rowsScanned)

            // The engine in memory keeps no statistics on fields: it is told, and reads every row.
            val byField = lake.explain("from events | where n > 1 and n <= 3")
            assertEquals("in the order of arrival; a hint for storage on n", byField.steps[0].note)
            assertEquals(5, byField.statistics.rowsScanned)

            // Nothing is told that the query does not ask of every row, or that is no value of the right kind.
            assertEquals(5, lake.explain("from events | where _id == \"id-000002\" or type == \"run\"").statistics.rowsScanned)
            assertEquals(5, lake.explain("from events | extend x = 1 | where _id == \"id-000002\"").statistics.rowsScanned)
            assertEquals(5, lake.explain("from events | where _id == :id", "id" to 5).statistics.rowsScanned)
            assertEquals(5, lake.explain("from events | where _createdAt > :since", "since" to "2026").statistics.rowsScanned)
            assertEquals("in the order of arrival", lake.explain("from events | where lower(type) == \"run\"").steps[0].note)
            assertNull(lake.explain("from events | where n > 1").steps[1].note)
        }

    @Test
    fun whatTheLakeDoesToAnswerSoonerNeverChangesTheRows(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake
            val queries =
                listOf(
                    "from events | sort n desc | limit 2",
                    "from events | sort n | limit 3 offset 1",
                    "from events | extend x = n | limit 2 offset 1",
                    "from events | sort _ingestedAt desc | limit 3",
                    "from events | where type == \"run\" | sort _ingestedAt desc",
                    "from events | sort _ingestedAt | limit 1",
                    "from events | where _id in [\"id-000005\", \"id-000001\"] and _createdAt >= @2026-01-01T00:00:00Z",
                    "from events | where 1 + 1 == 2 and n > 1 + 0 | project n, two = 1 + 1",
                    "from events | sort type | project type | limit 4 | distinct type",
                )
            val rewritten = queries.map { lake.query(it).rows }
            val steps = lake.explain(queries[0]).kinds()

            (lake as LocalLakePile).rewrites = false

            assertEquals(rewritten, queries.map { lake.query(it).rows })
            assertEquals(listOf(Read, Top), steps)
            assertEquals(listOf(Read, Sort, Limit), lake.explain(queries[0]).kinds())
            assertEquals(5, lake.explain(queries[6]).statistics.rowsScanned)
        }

    @Test
    fun anExplanationShowsNoValueOfAParameterAndNothingOfARecord(): TestResult =
        queryTest { under ->
            under.store(
                pileObject {
                    "owner" to "private-content"
                    "n" to 1
                },
            )

            val explanation =
                under.lake.explain(
                    "from events | where owner == :who and n == 1 | project owner | sort owner | limit 1",
                    "who" to "s3cret-value",
                )
            val everything =
                explanation.text + explanation + explanation.steps.joinToString { "${it.damql} ${it.note} $it" } + explanation.statistics

            assertFalse(everything.contains("s3cret-value"))
            assertFalse(everything.contains("private-content"))
            assertTrue(explanation.text.contains("where owner == :who and n == 1"))
            val built = under.lake.explain(query("events") { where { field("owner") eq "typed-in-kotlin" } })
            assertTrue(built.text.contains("where owner == \"typed-in-kotlin\""), "a literal of the query is shown as it stands in it")
            assertFalse(built.toString().contains("typed-in-kotlin"))
        }
}
