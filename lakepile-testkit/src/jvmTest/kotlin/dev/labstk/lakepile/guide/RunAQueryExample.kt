package dev.labstk.lakepile.guide

import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Protects the page `docs/guide/run-a-query.md`: every snippet on it is a region of this file,
 * and each test runs what its snippet shows.
 */
class RunAQueryExample {
    private suspend fun lakeWithWorkouts(): LakePile {
        val lake = LakePile.inMemory()
        val workouts = lake.collection("workouts")
        workouts.add(pileObject { "activity" to "run"; "distanceKilometers" to 8.4; "minutes" to 42 })
        workouts.add(pileObject { "activity" to "swim"; "distanceKilometers" to 1.5; "minutes" to 35 })
        workouts.add(pileObject { "activity" to "run"; "distanceKilometers" to 21.1; "minutes" to 118 })
        workouts.add(pileObject { "activity" to "run"; "distanceKilometers" to 5.0; "minutes" to 27 })
        workouts.add(pileObject { "activity" to "walk"; "minutes" to 60 })
        return lake
    }

    @Test
    fun `the first program of the page runs and prints its rows and its record`() =
        runTest {
            val printed = ByteArrayOutputStream()
            val standardOutput = System.out
            System.setOut(PrintStream(printed, true))
            try {
                dev.labstk.lakepile.guide.run
                    .main()
            } finally {
                System.setOut(standardOutput)
            }

            assertEquals(
                listOf(
                    """{"distanceKilometers":21.1,"minutes":118}""",
                    """{"distanceKilometers":8.4,"minutes":42}""",
                    """{"activity":"run","distanceKilometers":21.1,"minutes":118}""",
                ),
                printed.toString().trim().lines(),
            )
        }

    @Test
    fun `a query written as text gives its rows`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start run-text
            val longest =
                lake.query(
                    """
                    from workouts
                    | where activity == :activity
                    | sort distanceKilometers desc
                    | limit 2
                    """,
                    "activity" to "run",
                )

            val distances = longest.rows.map { it["distanceKilometers"] } // 21.1, then 8.4
            // snippet:end run-text
            assertEquals(listOf<PileValue?>(PileValue.Float(21.1), PileValue.Float(8.4)), distances)
            assertEquals(2, longest.statistics.rowsReturned)
            assertEquals(emptyList(), longest.warnings)
            lake.close()
        }

    @Test
    fun `the same query built in Kotlin gives the same rows`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start run-built
            val longest =
                lake.query(
                    query("workouts") {
                        where { field("activity") eq "run" }
                        sortByDesc("distanceKilometers")
                        limit(2)
                    },
                )
            // snippet:end run-built
            val fromText = lake.query("from workouts | where activity == \"run\" | sort distanceKilometers desc | limit 2")
            assertEquals(fromText.rows, longest.rows)
            assertEquals(2, longest.rows.size)
            lake.close()
        }

    @Test
    fun `project makes rows with the columns a query names`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start run-project
            val paces =
                lake.query(
                    """
                    from workouts
                    | where activity == "run"
                    | project distanceKilometers, pace = round(minutes / distanceKilometers, 1)
                    | sort pace
                    """,
                )

            val columns = paces.columns // distanceKilometers, pace
            val fastest = paces.rows.first() // {"distanceKilometers":8.4,"pace":5.0}
            // snippet:end run-project
            assertEquals(listOf("distanceKilometers", "pace"), columns)
            assertEquals(pileObject { "distanceKilometers" to 8.4; "pace" to 5.0 }, fastest)
            assertEquals(3, paces.rows.size)
            lake.close()
        }

    @Test
    fun `a collection finds its records by a query`() =
        runTest {
            val lake = lakeWithWorkouts()
            val workouts = lake.collection("workouts")
            // snippet:start find
            val runs: List<PileRecord> = workouts.find("where activity == :activity | sort minutes", "activity" to "run")

            val sameRuns = workouts.find { where { field("activity") eq "run" }; sortBy("minutes") }

            val everything = workouts.find()
            // snippet:end find
            assertEquals(listOf(27L, 42L, 118L), runs.map { (it.data["minutes"] as PileValue.Int).value })
            assertEquals(runs, sameRuns)
            assertEquals(5, everything.size)
            lake.close()
        }

    @Test
    fun `find gives records and refuses a query that gives rows`() =
        runTest {
            val lake = lakeWithWorkouts()
            val workouts = lake.collection("workouts")
            // snippet:start find-refuses
            val failure =
                runCatching { workouts.find("project activity") }.exceptionOrNull() as LakePileException

            val code = failure.code // invalid_query
            val message = failure.message // Records are not kept in the project stage, at line 1, column 1.
            val hint = failure.hint // Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.
            // snippet:end find-refuses
            assertEquals("invalid_query", code)
            assertEquals("Records are not kept in the project stage, at line 1, column 1.", message)
            assertEquals("Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.", hint)
            assertEquals("not_record_preserving", failure.diagnostics.single().code)
            lake.close()
        }

    @Test
    fun `explain shows what the lake did`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start explain
            val explanation = lake.explain("from workouts | where activity == :activity | sort minutes desc | limit 2", "activity" to "run")

            val steps = explanation.steps.map { it.kind } // Read, Where, Top
            val read = explanation.statistics.rowsScanned // 5
            println(explanation.text)
            // snippet:end explain
            assertEquals(listOf(ExplainStep.Kind.Read, ExplainStep.Kind.Where, ExplainStep.Kind.Top), steps)
            assertEquals(5, read)
            // The text the page shows below the snippet.
            assertEquals(
                """
                from workouts
                | where activity == :activity
                | sort minutes desc
                | limit 2

                1. from workouts, in the order of arrival; a hint for storage on activity: 5 rows
                2. where activity == :activity: 5 rows in, 3 out
                3. sort minutes desc | limit 2, as one step that holds 2 rows at most: 3 rows in, 2 out

                Rows read: 5. Rows returned: 2.
                """.trimIndent(),
                explanation.text,
            )
            // snippet:start explain-built
            val ofBuilt =
                lake.explain(
                    query("workouts") {
                        where { field("activity") eq "run" }
                        sortByDesc("minutes")
                        limit(2)
                    },
                )

            val kinds = ofBuilt.steps.map { it.kind } // Read, Where, Top
            val rowsOfEach = ofBuilt.steps.map { it.rowsOut } // 5, 3, 2
            // snippet:end explain-built
            assertEquals(steps, kinds)
            assertEquals(listOf(5L, 3L, 2L), rowsOfEach)
            lake.close()
        }

    @Test
    fun `a comparison that can never be true is told with the result`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start a-warning
            // The moment was meant as a time, and is handed over as a text.
            val result = lake.query("from workouts | where _createdAt >= :since", "since" to "2026-01-01T00:00:00Z")

            val rows = result.rows.size // 0
            val warning = result.warnings.single()
            // warning.code:    kind_mismatch
            // warning.message: The comparison _createdAt >= :since was true for no row: in 5 rows it compared a time with a text
            //                  in the where stage, at line 1, column 34.
            // warning.hint:    A time and a text are never in order. Give the value as a time: @2026-12-01 in a text, an Instant as
            //                  a parameter. time(…) takes a text in its full form only: "2026-12-01T00:00:00Z".
            // snippet:end a-warning
            assertEquals(0, rows)
            assertEquals("kind_mismatch", warning.code)
            assertEquals(
                "The comparison _createdAt >= :since was true for no row: in 5 rows it compared a time with a text " +
                    "in the where stage, at line 1, column 34.",
                warning.message,
            )
            assertEquals(
                "A time and a text are never in order. Give the value as a time: @2026-12-01 in a text, an Instant as a parameter. time(…) takes a text in its full form only: \"2026-12-01T00:00:00Z\".",
                warning.hint,
            )

            // snippet:start a-warning-fixed
            val since = Instant.parse("2026-01-01T00:00:00Z")
            val fixed = lake.query("from workouts | where _createdAt >= :since", "since" to since)
            // snippet:end a-warning-fixed
            assertEquals(5, fixed.rows.size)
            assertEquals(emptyList(), fixed.warnings)
            lake.close()
        }

    @Test
    fun `a query that gives more rows than the limit fails and gives nothing`() =
        runTest {
            // snippet:start limits
            val lake = LakePile.inMemory { queryLimits = QueryLimits(rowsReturned = 3) }
            repeat(4) { lake.collection("workouts").add(pileObject { "minutes" to 30 + it }) }

            val failure = runCatching { lake.query("from workouts") }.exceptionOrNull() as LakePileException
            // failure.code:    limit_exceeded
            // failure.message: The query gives more than 3 rows.
            // failure.hint:    Add a limit stage to the query, or raise the limit where the lake is opened:
            //                  queryLimits = QueryLimits(rowsReturned = …), at most 1000000.

            val firstThree = lake.query("from workouts | limit 3") // a query says itself how many rows it wants
            // snippet:end limits
            assertEquals("limit_exceeded", failure.code)
            assertEquals("The query gives more than 3 rows.", failure.message)
            assertEquals(
                "Add a limit stage to the query, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(rowsReturned = …), at most 1000000.",
                failure.hint,
            )
            assertEquals(3, firstThree.rows.size)
            assertEquals(3, lake.info().queryLimits.rowsReturned)
            lake.close()
        }

    @Test
    fun `records are deleted by a day that begins where their user lives`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection("workouts")
            // In Warsaw, an hour ahead of UTC, the second of these was made in the first hour of 2026.
            workouts.add(pileObject { "activity" to "run" }, createdAt = Instant.parse("2025-12-31T22:30:00Z"))
            workouts.add(pileObject { "activity" to "walk" }, createdAt = Instant.parse("2025-12-31T23:30:00Z"))
            // snippet:start delete-before-a-day
            val deletedOfLastYear = workouts.deleteWhere("_createdAt < @2026-01-01", timeZone = "Europe/Warsaw")
            // snippet:end delete-before-a-day
            assertEquals(1, deletedOfLastYear)
            assertEquals(1, workouts.find("where activity == \"walk\"").size)
            lake.close()
        }

    @Test
    fun `records are deleted by a condition and never all of them by a slip`() =
        runTest {
            val lake = lakeWithWorkouts()
            val workouts = lake.collection("workouts")
            // snippet:start delete-where
            val deleted = workouts.deleteWhere("activity == :activity", "activity" to "swim") // 1

            val alsoDeleted = workouts.deleteWhere { field("minutes") gt 100 } // 1
            // snippet:end delete-where
            assertEquals(1, deleted)
            assertEquals(1, alsoDeleted)
            assertEquals(3, workouts.find().size)

            // snippet:start delete-everything
            val failure = runCatching { workouts.deleteWhere("true") }.exceptionOrNull() as LakePileException
            // failure.code:    invalid_query
            // failure.message: The condition is true for every record.
            // failure.hint:    To delete every record of a collection, call clear(). It says what it does.

            val all = workouts.clear() // 3
            // snippet:end delete-everything
            assertEquals("invalid_query", failure.code)
            assertEquals("The condition is true for every record.", failure.message)
            assertEquals("To delete every record of a collection, call clear(). It says what it does.", failure.hint)
            assertEquals(3, all)
            lake.close()
        }

    @Test
    fun `a condition that would delete more than was meant is refused`() =
        runTest {
            val lake = lakeWithWorkouts()
            val workouts = lake.collection("workouts")
            // snippet:start delete-slips
            // The colon is forgotten: `activity == activity` is true for every record.
            val noColon =
                runCatching {
                    workouts.deleteWhere("activity == activity", "activity" to "swim")
                }.exceptionOrNull() as LakePileException
            // noColon.message: The parameter 'activity' was given, and the condition does not use it.
            // noColon.hint:    Write :activity where its value belongs, or leave the parameter out.

            // Two lines that are not joined: a block gives its last line, and the first would be dropped.
            val notJoined =
                runCatching {
                    workouts.deleteWhere {
                        field("activity") eq "run"
                        field("minutes") lt 60
                    }
                }.exceptionOrNull() as LakePileException
            // notJoined.message: A condition in the block is no part of its result: activity == :literal1.

            val deleted = workouts.deleteWhere { (field("activity") eq "run") and (field("minutes") lt 60) } // 2
            // snippet:end delete-slips
            assertEquals("The parameter 'activity' was given, and the condition does not use it.", noColon.message)
            assertEquals("Write :activity where its value belongs, or leave the parameter out.", noColon.hint)
            assertEquals("A condition in the block is no part of its result: activity == :literal1.", notJoined.message)
            assertEquals(2, deleted)
            assertEquals(3, workouts.find().size)
            lake.close()
        }

    @Test
    fun `a column that cannot be there and a text for a field are refused`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start a-column-that-is-not-there
            val misspelled =
                runCatching {
                    lake.query("from workouts | summarize sessions = count() by kind = activity | sort kin")
                }.exceptionOrNull() as LakePileException
            // misspelled.message: Unknown column 'kin' in the sort stage, at line 1, column 72.
            // misspelled.hint:    Did you mean 'kind'?

            val quoted =
                runCatching {
                    lake.query(query("workouts") { summarize { "minutes" to sum("minutes") } })
                }.exceptionOrNull() as LakePileException
            // quoted.message: The argument of 'sum' is a text and not a field in the summarize stage (stage 1).
            // quoted.hint:    Write the field as field(…): sum(field("minutes")).
            // snippet:end a-column-that-is-not-there
            assertEquals("Unknown column 'kin' in the sort stage, at line 1, column 72.", misspelled.message)
            assertEquals("Did you mean 'kind'?", misspelled.hint)
            assertEquals("The argument of 'sum' is a text and not a field in the summarize stage (stage 1).", quoted.message)
            assertEquals("Write the field as field(…): sum(field(\"minutes\")).", quoted.hint)
            lake.close()
        }

    @Test
    fun `describe says what the records of a collection hold`() =
        runTest {
            val lake = lakeWithWorkouts()
            val workouts = lake.collection("workouts")
            // snippet:start describe
            val schema = workouts.describe()

            val fields = schema.fields.map { "${it.path}: ${it.kinds}, in ${it.records} of ${schema.records}" }
            // activity: {text=5}, in 5 of 5
            // distanceKilometers: {float=4}, in 4 of 5
            // minutes: {int=5}, in 5 of 5
            // snippet:end describe
            assertEquals(
                listOf("activity: {text=5}, in 5 of 5", "distanceKilometers: {float=4}, in 4 of 5", "minutes: {int=5}, in 5 of 5"),
                fields,
            )
            assertTrue(schema.complete)
            lake.close()
        }

    @Test
    fun `a query that is not valid fails before anything is read and says where`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start a-mistake
            val failure = runCatching { lake.query("from workouts | where activity == :activty", "activity" to "run") }.exceptionOrNull()
            failure as LakePileException

            val diagnostic = failure.diagnostics.single()
            // diagnostic.code:    unknown_parameter
            // diagnostic.message: No value was given for the parameter ':activty', which is used in the where stage, at line 1, column 35.
            // diagnostic.hint:    Did you mean ':activity'?
            // snippet:end a-mistake
            assertEquals("invalid_query", failure.code)
            assertEquals("unknown_parameter", diagnostic.code)
            assertEquals(
                "No value was given for the parameter ':activty', which is used in the where stage, at line 1, column 35.",
                diagnostic.message,
            )
            assertEquals("Did you mean ':activity'?", diagnostic.hint)
            assertEquals(diagnostic.message, failure.message)
            lake.close()
        }
}
