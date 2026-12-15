package dev.labstk.lakepile.guide

import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Protects the page `docs/guide/ask-a-question.md`: every snippet on it is a region of this
 * file, and each test runs what its snippet shows.
 */
class AskAQuestionExample {
    /**
     * Seven workouts around the night of 2026-10-25, when the clocks of `Europe/Warsaw` went
     * back an hour. The one of 23:30 UTC on that Sunday was made on Monday morning in Warsaw.
     */
    private suspend fun lakeWithWorkouts(): LakePile {
        val lake = LakePile.inMemory()
        val workouts = lake.collection("workouts")

        suspend fun workout(
            at: String,
            activity: String,
            minutes: Long,
            distanceKilometers: Double? = null,
        ) {
            workouts.add(
                pileObject {
                    "activity" to activity
                    "minutes" to minutes
                    if (distanceKilometers != null) "distanceKilometers" to distanceKilometers
                },
                createdAt = Instant.parse(at),
            )
        }
        workout("2026-10-20T16:00:00Z", "run", 42, 8.5)
        workout("2026-10-21T06:15:00Z", "swim", 35, 1.5)
        workout("2026-10-24T08:00:00Z", "run", 27, 5.0)
        workout("2026-10-25T09:00:00Z", "walk", 60)
        workout("2026-10-25T23:30:00Z", "run", 118, 21.0)
        workout("2026-10-28T17:00:00Z", "run", 31, 6.0)
        workout("2026-10-29T06:10:00Z", "swim", 40, 2.0)
        return lake
    }

    private fun time(text: String): PileValue = PileValue.Time(Instant.parse(text))

    @Test
    fun `a question about every week gives one row for each week`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start ask
            val perWeek =
                lake.query(
                    """
                    from workouts
                    | where activity == :activity
                    | summarize sessions = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w)
                    | sort week desc
                    | limit 8
                    """,
                    "activity" to "run",
                )

            val columns = perWeek.columns // week, sessions, kilometers
            val latest = perWeek.rows.first() // the week of 2026-10-26T00:00:00Z: 1 session, 6.0 kilometers
            // snippet:end ask
            assertEquals(listOf("week", "sessions", "kilometers"), columns)
            assertEquals(
                listOf(
                    pileObject { "week" to time("2026-10-26T00:00:00Z"); "sessions" to 1; "kilometers" to 6.0 },
                    pileObject { "week" to time("2026-10-19T00:00:00Z"); "sessions" to 3; "kilometers" to 34.5 },
                ),
                perWeek.rows,
            )
            assertEquals(latest, perWeek.rows[0])
            assertEquals(emptyList(), perWeek.warnings)
            lake.close()
        }

    @Test
    fun `the same question built in Kotlin gives the same rows`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start ask-built
            val perWeek =
                lake.query(
                    query("workouts") {
                        where { field("activity") eq "run" }
                        summarize {
                            "sessions" to count()
                            "kilometers" to sum(field("distanceKilometers"))
                            by("week" to bucket(createdAt, 1.weeks))
                        }
                        sortByDesc("week")
                        limit(8)
                    },
                )
            // snippet:end ask-built
            val fromText =
                lake.query(
                    "from workouts | where activity == \"run\" " +
                        "| summarize sessions = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w) " +
                        "| sort week desc | limit 8",
                )
            assertEquals(fromText.rows, perWeek.rows)
            assertEquals(2, perWeek.rows.size)
            lake.close()
        }

    @Test
    fun `a summarize without by gives one row and the aggregates skip what is not there`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start one-row
            val all =
                lake.query(
                    """
                    from workouts
                    | summarize workouts = count(), withDistance = count(distanceKilometers),
                        kilometers = sum(distanceKilometers), averageMinutes = avg(minutes),
                        longest = max(distanceKilometers), activities = countDistinct(activity)
                    """,
                )

            val row = all.rows.single()
            // {"workouts":7,"withDistance":6,"kilometers":44.0,"averageMinutes":50.42857142857143,"longest":21.0,"activities":3}
            // snippet:end one-row
            assertEquals(
                pileObject {
                    "workouts" to 7
                    "withDistance" to 6
                    "kilometers" to 44.0
                    "averageMinutes" to 353.0 / 7
                    "longest" to 21.0
                    "activities" to 3
                },
                row,
            )
            lake.close()
        }

    @Test
    fun `one row for each group and argMax names the row of the largest`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start groups
            val perActivity =
                lake.query(
                    """
                    from workouts
                    | summarize minutes = sum(minutes), firstAt = min(_createdAt),
                        longestSessionAt = argMax(minutes, _createdAt) by activity
                    | sort activity
                    """,
                )

            val activities = perActivity.rows.map { it["activity"] } // run, swim, walk
            // snippet:end groups
            assertEquals(listOf<PileValue?>(PileValue.Text("run"), PileValue.Text("swim"), PileValue.Text("walk")), activities)
            assertEquals(
                pileObject {
                    "activity" to "run"
                    "minutes" to 218
                    "firstAt" to time("2026-10-20T16:00:00Z")
                    "longestSessionAt" to time("2026-10-25T23:30:00Z")
                },
                perActivity.rows[0],
            )
            lake.close()
        }

    @Test
    fun `a time zone moves the weeks to where people count them`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start time-zone
            val perWeek =
                lake.query(
                    """
                    set timeZone = "Europe/Warsaw"
                    from workouts
                    | where activity == "run"
                    | summarize sessions = count() by week = bucket(_createdAt, 1w)
                    | sort week asc
                    """,
                )

            val weeks = perWeek.rows
            // the week of 2026-10-18T22:00:00Z, 2 sessions: Monday 19 October, 00:00 in Warsaw
            // the week of 2026-10-25T23:00:00Z, 2 sessions: Monday 26 October, 00:00 in Warsaw
            // snippet:end time-zone
            assertEquals(
                listOf(
                    pileObject { "week" to time("2026-10-18T22:00:00Z"); "sessions" to 2 },
                    pileObject { "week" to time("2026-10-25T23:00:00Z"); "sessions" to 2 },
                ),
                weeks,
            )
            lake.close()
        }

    @Test
    fun `the day the clocks go back is twenty-five hours long`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start long-day
            val perDay =
                lake.query(
                    """
                    set timeZone = "Europe/Warsaw"
                    from workouts
                    | where _createdAt >= @2026-10-25 and _createdAt < @2026-10-27
                    | summarize workouts = count() by day = bucket(_createdAt, 1d), weekday = weekday(_createdAt)
                    | sort day
                    """,
                )

            val days = perDay.rows
            // the day of 2026-10-24T22:00:00Z, weekday 7, 1 workout: Sunday, which starts at 22:00 UTC
            // the day of 2026-10-25T23:00:00Z, weekday 1, 1 workout: Monday, 25 hours later
            // snippet:end long-day
            assertEquals(
                listOf(
                    pileObject { "day" to time("2026-10-24T22:00:00Z"); "weekday" to 7; "workouts" to 1 },
                    pileObject { "day" to time("2026-10-25T23:00:00Z"); "weekday" to 1; "workouts" to 1 },
                ),
                days,
            )
            lake.close()
        }

    @Test
    fun `a time zone that the application has as a value`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start time-zone-value
            val zone = "Europe/Warsaw" // in an application: from the device, or from the settings of its user

            val perDay =
                lake.query(
                    "from workouts | where activity == :activity | summarize sessions = count() by day = bucket(_createdAt, 1d)",
                    "activity" to "run",
                    timeZone = zone,
                )
            // snippet:end time-zone-value
            assertEquals(4, perDay.rows.sumOf { (it["sessions"] as PileValue.Int).value })
            assertTrue(perDay.rows.any { it["day"] == PileValue.Time(Instant.parse("2026-10-25T23:00:00Z")) })
            lake.close()
        }

    @Test
    fun `a time zone set in Kotlin and the hour of the day`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start time-zone-built
            val perHour =
                lake.query(
                    query("workouts") {
                        timeZone = "America/New_York"
                        where { field("activity") eq "swim" }
                        summarize {
                            "sessions" to count()
                            by("hour" to hour(createdAt))
                        }
                    },
                )

            val hours = perHour.rows // {"hour":2,"sessions":2}: a quarter past six in the morning in UTC is two at night in New York
            // snippet:end time-zone-built
            assertEquals(listOf(pileObject { "hour" to 2; "sessions" to 2 }), hours)
            lake.close()
        }

    @Test
    fun `windows of a quarter of an hour are the same on every run`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start windows
            val perQuarter =
                lake.query(
                    """
                    from workouts
                    | where activity == "swim"
                    | project window = bucket(_createdAt, 15m)
                    | sort window
                    """,
                )

            val windows = perQuarter.rows // 06:15 and 06:10 lie in the windows that start at 06:15 and at 06:00
            // snippet:end windows
            assertEquals(
                listOf(
                    pileObject { "window" to time("2026-10-21T06:15:00Z") },
                    pileObject { "window" to time("2026-10-29T06:00:00Z") },
                ),
                windows,
            )
            lake.close()
        }

    @Test
    fun `a time zone that is not known is refused with the nearest name`() =
        runTest {
            val lake = lakeWithWorkouts()
            // snippet:start unknown-zone
            val failure =
                runCatching {
                    lake.query("set timeZone = \"Europe/Warsaa\" from workouts | summarize count() by day = bucket(_createdAt, 1d)")
                }.exceptionOrNull() as LakePileException

            val code = failure.diagnostics.single().code // unknown_time_zone
            val message = failure.message // Unknown time zone 'Europe/Warsaa', at line 1, column 16.
            val hint = failure.hint // Did you mean 'Europe/Warsaw'?
            // snippet:end unknown-zone
            assertEquals("invalid_query", failure.code)
            assertEquals("unknown_time_zone", code)
            assertEquals("Unknown time zone 'Europe/Warsaa', at line 1, column 16.", message)
            assertEquals("Did you mean 'Europe/Warsaw'?", hint)
            lake.close()
        }

    @Test
    fun `a sum that no whole number can hold is null and the result says so`() =
        runTest {
            val lake = LakePile.inMemory()
            val counters = lake.collection("counters")
            counters.add(pileObject { "ticks" to Long.MAX_VALUE })
            counters.add(pileObject { "ticks" to 1 })
            // snippet:start too-large
            val total = lake.query("from counters | summarize ticks = sum(ticks), average = avg(ticks)")

            val row = total.rows.single() // {"ticks":null,"average":4.611686018427388E18}
            val warning = total.warnings.single()
            // sum_too_large: The column 'ticks' is too large for a whole number in 1 group, and is null there
            // in the summarize stage, at line 1, column 35.
            // Hint: A whole number has 64 bits. For an approximate total, add fractional numbers: sum(toFloat(x)).
            // snippet:end too-large
            assertEquals(pileObject { "ticks" to null; "average" to 4.611686018427388E18 }, row)
            assertEquals("sum_too_large", warning.code)
            assertEquals(
                "The column 'ticks' is too large for a whole number in 1 group, and is null there in the summarize stage, " +
                    "at line 1, column 35.",
                warning.message,
            )
            assertEquals("A whole number has 64 bits. For an approximate total, add fractional numbers: sum(toFloat(x)).", warning.hint)
            lake.close()
        }

    @Test
    fun `explain shows the summarize as a step and that the lake skipped by the time`() =
        runTest {
            val lake = lakeWithWorkouts()
            val explanation =
                lake.explain(
                    "from workouts | where _createdAt >= @2026-10-26T00:00:00Z | summarize count() by day = bucket(_createdAt, 1d)",
                )
            assertEquals(
                listOf(ExplainStep.Kind.Read, ExplainStep.Kind.Where, ExplainStep.Kind.Summarize),
                explanation.steps.map { it.kind },
            )
            assertEquals("in the order of arrival; a hint for storage on _createdAt", explanation.steps[0].note)
            lake.close()
        }

    @Test
    fun `shift is not in the language and its diagnostic says what to write`() =
        runTest {
            val lake = lakeWithWorkouts()
            val failure = assertFailsWith<LakePileException> { lake.query("from workouts | extend due = shift(_createdAt, 1d)") }
            assertEquals("unknown_function", failure.diagnostics.single().code)
            assertEquals(
                "DamQL has no shift. Add or subtract a length of time: _createdAt + 7d. " +
                    "Moving a date by months or years is left to the application.",
                failure.hint,
            )
            lake.close()
        }
}
