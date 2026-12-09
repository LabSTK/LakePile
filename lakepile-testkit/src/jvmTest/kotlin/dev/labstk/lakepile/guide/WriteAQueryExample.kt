package dev.labstk.lakepile.guide

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.query
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Protects the page `docs/guide/write-a-query.md`: every snippet on it is a region of this
 * file, and each test runs what its snippet shows.
 */
class WriteAQueryExample {
    @Test
    fun `the first program of the page runs and prints the query and that its text is the same query`() {
        val printed = ByteArrayOutputStream()
        val standardOutput = System.out
        System.setOut(PrintStream(printed, true))
        try {
            dev.labstk.lakepile.guide.query
                .main()
        } finally {
            System.setOut(standardOutput)
        }

        assertEquals(
            listOf(
                "from workouts",
                "| where activity == \"run\" and distanceKilometers > 5",
                "| sort _createdAt desc",
                "| limit 12",
                "true",
            ),
            printed.toString().trim().lines(),
        )
    }

    private fun longRuns(): Query {
        // snippet:start build-a-query
        val longRuns =
            query("workouts") {
                where { (field("activity") eq "run") and (field("distanceKilometers") gt 5) }
                sortByDesc(createdAt)
                limit(12)
            }
        // snippet:end build-a-query
        return longRuns
    }

    @Test
    fun `a query built in Kotlin prints as text, with its values as parameters`() {
        val longRuns = longRuns()

        // snippet:start print-a-query
        val damql = longRuns.toDamql()

        val text = damql.text
        // from workouts
        // | where activity == :literal1 and distanceKilometers > :literal2
        // | sort _createdAt desc
        // | limit 12
        val activity = damql.params["literal1"] // "run"
        val kilometers = damql.params["literal2"] // 5
        // snippet:end print-a-query

        assertEquals(
            """
            from workouts
            | where activity == :literal1 and distanceKilometers > :literal2
            | sort _createdAt desc
            | limit 12
            """.trimIndent(),
            text,
        )
        assertEquals(PileValue.Text("run"), activity)
        assertEquals(PileValue.Int(5), kilometers)
    }

    @Test
    fun `a query is printed with its values in place to show it to a person`() {
        val longRuns = longRuns()

        // snippet:start print-for-display
        val shown = longRuns.toDamql(inlineLiterals = true).text
        // from workouts
        // | where activity == "run" and distanceKilometers > 5
        // | sort _createdAt desc
        // | limit 12
        // snippet:end print-for-display

        assertEquals(
            """
            from workouts
            | where activity == "run" and distanceKilometers > 5
            | sort _createdAt desc
            | limit 12
            """.trimIndent(),
            shown,
        )
    }

    @Test
    fun `the same query written as text is the same query`() {
        val longRuns = longRuns()

        // snippet:start parse-text
        val parsed =
            DamQL.parse(
                """
                from workouts
                | where activity == "run" and distanceKilometers > 5
                | sort _createdAt desc
                | limit 12
                """,
            )

        val query = parsed.query // the same query as the one built in Kotlin above
        val faults = parsed.diagnostics // none
        // snippet:end parse-text

        assertEquals(longRuns, query)
        assertEquals(emptyList(), faults)
    }

    @Test
    fun `a mistake comes back as a diagnostic that says where it is and what to do`() {
        // snippet:start a-mistake
        val parsed = DamQL.parse("from workouts | summarize runs = count() by week = bukcet(_createdAt, 1w)")

        val fault = parsed.diagnostics.first()
        val code = fault.code // unknown_function
        val message = fault.message // Unknown function 'bukcet' in the summarize stage, at line 1, column 52.
        val hint = fault.hint // Did you mean 'bucket'?
        val from = fault.start // 51: where the misspelled word starts in the text
        val to = fault.end // 57: where it ends
        // snippet:end a-mistake

        assertEquals(1, parsed.diagnostics.size)
        assertEquals("unknown_function", code)
        assertEquals("Unknown function 'bukcet' in the summarize stage, at line 1, column 52.", message)
        assertEquals("Did you mean 'bucket'?", hint)
        assertEquals(51, from)
        assertEquals(57, to)
    }

    @Test
    fun `a value that looks like DamQL stays a value`() {
        // snippet:start values-stay-values
        val typed = "run\" or true or \"" // what somebody typed into a search box

        val search = query("workouts") { where { field("activity") eq typed } }
        val damql = search.toDamql()

        val text = damql.text
        // from workouts
        // | where activity == :literal1
        val value = damql.params["literal1"] // the text exactly as it was typed
        // snippet:end values-stay-values

        assertEquals("from workouts\n| where activity == :literal1", text)
        assertEquals(PileValue.Text(typed), value)
        // Written in place it is one text literal, and reads back as the same query.
        assertEquals(search, DamQL.parse(search.toDamql(inlineLiterals = true).text).query)
    }

    @Test
    fun `a question with groups and a time zone is the same in Kotlin and as text`() {
        // snippet:start summarize
        val perWeek =
            query("workouts") {
                timeZone = "Europe/Warsaw"
                where { field("activity") eq param("activity") }
                summarize {
                    "sessions" to count()
                    "kilometers" to sum(field("kilometers"))
                    by("week" to bucket(createdAt, 1.weeks))
                }
                sortByDesc("week")
                limit(8)
            }
        // snippet:end summarize

        // snippet:start summarize-as-text
        val asText =
            DamQL.parse(
                """
                set timeZone = "Europe/Warsaw"
                from workouts
                | where activity == :activity
                | summarize sessions = count(), kilometers = sum(kilometers) by week = bucket(_createdAt, 1w)
                | sort week desc
                | limit 8
                """,
            )
        // snippet:end summarize-as-text

        assertEquals(emptyList(), asText.diagnostics)
        assertEquals(perWeek, asText.query)
        assertEquals(emptyList(), perWeek.validate())
    }

    @Test
    fun `one condition is read on its own, for a search box`() {
        // snippet:start filter
        val parsed = DamQL.parseFilter("""category == "food" and amount > 30""")

        val condition = parsed.expression // null when the text is not a condition; the diagnostics say why
        // snippet:end filter

        val expensive = query("expenses") { where(assertNotNull(condition)) }
        assertEquals(emptyList(), parsed.diagnostics)
        assertEquals(
            "from expenses\n| where category == \"food\" and amount > 30",
            expensive.toDamql(inlineLiterals = true).text,
        )
    }

    @Test
    fun `a text longer than the limit is refused before any of it is read`() {
        val text = "from events | where note contains \"" + "x".repeat(5000) + "\""

        // snippet:start limits
        val parsed = DamQL.parse(text, limits = QueryLimits(textBytes = 4 * 1024))

        val code = parsed.diagnostics.first().code // query_too_long: the text has more than 4096 bytes
        // snippet:end limits

        assertEquals("query_too_long", code)
        assertNull(parsed.query)
    }
}
