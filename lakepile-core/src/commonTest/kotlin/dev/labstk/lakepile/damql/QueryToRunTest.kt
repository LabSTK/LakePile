@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryToRun
import dev.labstk.lakepile.RunChecks
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.checkConditionToRun
import dev.labstk.lakepile.checkQueryToRun
import dev.labstk.lakepile.failureOf
import dev.labstk.lakepile.queryParamsOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Protects what is checked before a lake runs a query, beyond the checks of the language: that
 * the query has the right source, that every parameter was given, and that nothing is run that
 * this version cannot run. Each fault is refused by a code and says what to do.
 */
class QueryToRunTest {
    private fun forALake(
        text: String,
        params: QueryParams = QueryParams.Empty,
    ): QueryToRun = readQueryToRun(text, params, QueryLimits.Default, recordsOnly = false, RunChecks())

    private fun forACollection(
        text: String,
        collection: String,
        recordsOnly: Boolean = true,
    ): QueryToRun = readQueryToRun(text, QueryParams.Empty, QueryLimits.Default, recordsOnly, RunChecks(collection))

    private fun onlyFault(checked: QueryToRun): Diagnostic {
        assertEquals(1, checked.diagnostics.size, "expected one diagnostic, got ${checked.diagnostics}")
        return checked.diagnostics.single()
    }

    @Test
    fun aDurationInMonthsOrYearsIsNoNumberAndTheHintNamesShift() {
        val fault = DamQL.parse("from e | where a > 1mo").diagnostics.single()

        assertEquals("misplaced_duration", fault.code)
        assertEquals("A duration in months or years is no number in the where stage, at line 1, column 20.", fault.message)
        assertEquals("Months and years have no fixed length. To move a time by them, use shift: shift(_createdAt, 1mo).", fault.hint)
        assertEquals(19, fault.start)
        assertEquals(22, fault.end)
        assertEquals(
            "misplaced_duration",
            DamQL
                .parse("from e | extend x = 1y")
                .diagnostics
                .single()
                .code,
        )
        assertEquals(
            "misplaced_duration",
            DamQL
                .parse("from e | sort a + 2y")
                .diagnostics
                .single()
                .code,
        )
        assertEquals(
            "misplaced_duration",
            DamQL
                .parseFilter("a > lower(1mo)")
                .diagnostics
                .single()
                .code,
        )
    }

    @Test
    fun aDurationOfAnyUnitMayStandAsTheUnitOfBucketAndShiftAndAFixedOneAnywhere() {
        assertEquals(emptyList(), DamQL.parse("from e | where shift(a, 1mo) > bucket(b, 1y)").diagnostics)
        assertEquals(emptyList(), DamQL.parse("from e | where a > 90s and a > 15m and a > 12h and a > 7d and a > 2w").diagnostics)
        // Only the second argument is the unit.
        assertEquals(
            "misplaced_duration",
            DamQL
                .parse("from e | where shift(1mo, 1d) == a")
                .diagnostics
                .single()
                .code,
        )
    }

    @Test
    fun aFunctionThatOtherLanguagesHaveAndDamqlDoesNotGetsAHintOnWhatToWrite() {
        val coalesce = DamQL.parse("from e | where coalesce(a, 0) > 1").diagnostics.single()
        assertEquals("unknown_function", coalesce.code)
        assertEquals("Unknown function 'coalesce' in the where stage, at line 1, column 16.", coalesce.message)
        assertEquals("DamQL has no coalesce. Write if(a != null, a, b) for the first of two values that is not null.", coalesce.hint)

        val divide = DamQL.parse("from e | extend half = integerDivide(a, 2)").diagnostics.single()
        assertEquals("DamQL has no integerDivide. Write floor(a / b) to divide and drop what is left over.", divide.hint)
        // A name that is near one of the language still gets that one.
        assertEquals(
            "Did you mean 'lower'?",
            DamQL
                .parse("from e | where lowr(a) == 1")
                .diagnostics
                .single()
                .hint,
        )
    }

    @Test
    fun aQueryWithoutASourceIsNotForALake() {
        val fault = onlyFault(forALake("where a == 1"))

        assertEquals("missing_source", fault.code)
        assertEquals("The query names no collection.", fault.message)
        assertEquals(
            "Start it with from and a collection: from workouts | where …. Or hand it to a collection: collection.find(…).",
            fault.hint,
        )
        assertEquals(emptyList(), forALake("from workouts | where a == 1").diagnostics)
    }

    @Test
    fun aQueryThatNamesAnotherCollectionIsNotForThisOne() {
        val fault = onlyFault(forACollection("from workouts | limit 1", "events"))

        assertEquals("wrong_source", fault.code)
        assertEquals("The query reads 'workouts', and it was handed to the collection 'events', at line 1, column 6.", fault.message)
        assertEquals(
            "Leave from out: a collection is the source of every query that is handed to it. To read another collection, ask the lake.",
            fault.hint,
        )
        assertEquals(emptyList(), forACollection("from events | limit 1", "events").diagnostics)
        assertEquals(emptyList(), forACollection("limit 1", "events").diagnostics)
        assertEquals(emptyList(), forACollection("", "events").diagnostics)
    }

    @Test
    fun whatThisVersionDoesNotRunIsRefusedAndTheLanguageStillHasIt() {
        val notRunYet =
            listOf(
                "from e | summarize count()",
                "from e | extend x = bucket(a, 1h)",
                "from e | extend x = shift(a, 1mo)",
                "from e | where year(a) == 2026",
                "from e | where month(a) == 1",
                "from e | where day(a) == 1",
                "from e | where weekday(a) == 1",
                "from e | where hour(a) == 1",
                "from e | where a > @2026-11-22",
                "from e | where a > @2026-11-22T10:00:00",
                "set timeZone = \"Europe/Warsaw\" from e",
            )
        for (text in notRunYet) {
            val fault = onlyFault(forALake(text))
            assertEquals("not_supported_yet", fault.code, text)
            assertTrue(fault.hint!!.contains("This version runs where, extend, project, sort, limit and distinct."), text)
            assertEquals(emptyList(), DamQL.parse(text).diagnostics, text)
        }
        assertEquals(
            "summarize is not supported yet in the summarize stage, at line 1, column 10.",
            onlyFault(forALake(notRunYet[0])).message,
        )
        assertEquals(
            "The function 'bucket' is not supported yet in the extend stage, at line 1, column 21.",
            onlyFault(forALake(notRunYet[1])).message,
        )
        assertEquals(
            "Write the time with Z or an offset: @2026-11-22T00:00:00Z. This version runs where, extend, project, sort, limit and " +
                "distinct. Grouping, the functions of the calendar and time zones come with the next one.",
            onlyFault(forALake(notRunYet[8])).hint,
        )
        assertEquals("The time zone of a query is not supported yet.", onlyFault(forALake(notRunYet[10])).message)
        // A time with Z or an offset is a value like any other.
        assertEquals(emptyList(), forALake("from e | where a > @2026-11-22T10:00:00Z").diagnostics)
    }

    @Test
    fun aParameterThatWasNotGivenIsAFaultOfAQueryThatIsToRun() {
        val fault = onlyFault(forALake("from e | where a == :activity"))

        assertEquals("unknown_parameter", fault.code)
        assertEquals(
            "No value was given for the parameter ':activity', which is used in the where stage, at line 1, column 21.",
            fault.message,
        )
        assertEquals("Give every parameter of the query a value when it runs.", fault.hint)
        assertEquals(emptyList(), forALake("from e | where a == :activity", queryParamsOf("activity" to "run")).diagnostics)
        // A parameter that is given and not used is no fault.
        assertEquals(emptyList(), forALake("from e", queryParamsOf("activity" to "run")).diagnostics)
    }

    @Test
    fun recordsComeOnlyFromAQueryThatKeepsThem() {
        val fault = onlyFault(forACollection("project a", "events"))

        assertEquals("not_record_preserving", fault.code)
        assertEquals("Records are not kept in the project stage, at line 1, column 1.", fault.message)
        assertEquals(emptyList(), forACollection("project a", "events", recordsOnly = false).diagnostics)
    }

    @Test
    fun aQueryBuiltInKotlinGetsTheSameChecksWithoutAPlaceInAText() {
        val built = Query(null, listOf(Stage.Where(Expr.Param("p"))))

        val checked = checkQueryToRun(built, QueryParams.Empty, QueryLimits.Default, recordsOnly = false, RunChecks())

        assertEquals(listOf("missing_source", "unknown_parameter"), checked.diagnostics.map { it.code })
        assertEquals(
            "No value was given for the parameter ':p', which is used in the where stage (stage 1).",
            checked.diagnostics[1].message,
        )
        assertNull(checked.diagnostics[1].start)
    }

    @Test
    fun aConditionIsCheckedAsTheQueryWithThatOneWhereStage() {
        val read = readConditionToRun("a > 1mo and year(b) == 1", QueryParams.Empty, QueryLimits.Default)

        assertEquals(listOf("misplaced_duration", "not_supported_yet"), read.diagnostics.map { it.code })
        assertEquals("A duration in months or years is no number, at line 1, column 5.", read.diagnostics[0].message)
        assertIs<Stage.Where>(read.query!!.stages.single())
        assertNull(read.query.from)

        val condition = Expr.Call("==", listOf(Expr.Field(listOf(PathStep.Name("a"))), Expr.Param("p")))
        val built = checkConditionToRun(condition, QueryParams.Empty, QueryLimits.Default)
        assertEquals(listOf("unknown_parameter"), built.diagnostics.map { it.code })
        assertEquals(Stage.Where(condition), built.query!!.stages.single())

        val unread = readConditionToRun("a ==", QueryParams.Empty, QueryLimits.Default)
        assertNull(unread.query)
        assertEquals("syntax_error", unread.diagnostics.single().code)
    }

    @Test
    fun aLakeCanSayWhereInAQuerySomethingStandsInTheWordsOfTheChecks() {
        val fromText = forALake("from e | where a > :p", queryParamsOf("p" to 1))
        val placed =
            fromText.diagnostic(
                "kind_mismatch",
                "The comparison was true for no row",
                "A hint.",
                Diagnostic.Severity.Warning,
                0,
                0,
                emptyList(),
            )

        assertEquals("kind_mismatch", placed.code)
        assertEquals("The comparison was true for no row in the where stage, at line 1, column 18.", placed.message)
        assertEquals("A hint.", placed.hint)
        assertEquals(Diagnostic.Severity.Warning, placed.severity)
        assertEquals(17, placed.start)
        assertEquals(18, placed.end)

        val built = checkQueryToRun(fromText.query!!, queryParamsOf("p" to 1), QueryLimits.Default, recordsOnly = false, RunChecks())
        val unplaced =
            built.diagnostic(
                "kind_mismatch",
                "The comparison was true for no row",
                null,
                Diagnostic.Severity.Warning,
                0,
                0,
                emptyList(),
            )
        assertEquals("The comparison was true for no row in the where stage (stage 1).", unplaced.message)
        assertNull(unplaced.start)

        val condition = readConditionToRun("a > :p", queryParamsOf("p" to 1), QueryLimits.Default)
        val inACondition =
            condition.diagnostic(
                "kind_mismatch",
                "The comparison was true for no row",
                null,
                Diagnostic.Severity.Warning,
                0,
                0,
                emptyList(),
            )
        assertEquals("The comparison was true for no row, at line 1, column 3.", inACondition.message)
    }

    @Test
    fun theFailureOfAQueryHasTheWordsOfItsFirstFaultAndCarriesThemAll() {
        val faults = forALake("where a == :p and year(b) == 1").diagnostics
        assertEquals(3, faults.size)

        val failure = failureOf(faults)

        assertIs<LakePileException.InvalidQuery>(failure)
        assertEquals("invalid_query", failure.code)
        assertEquals(faults[0].message, failure.message)
        assertEquals(faults[0].hint, failure.hint)
        assertEquals(faults, failure.diagnostics)

        val tooLong = forALake("from e | where a == \"${"x".repeat(70_000)}\"")
        val limit = failureOf(tooLong.diagnostics)
        assertIs<LakePileException.LimitExceeded>(limit)
        assertEquals("query_too_long", limit.diagnostics.single().code)
        assertNotNull(limit.hint)
    }

    @Test
    fun aTextThatIsNoQueryGivesNoQueryAndItsSyntaxFault() {
        val unread = forALake("from e | wher a")

        assertNull(unread.query)
        assertEquals("unknown_stage", unread.diagnostics.single().code)
    }
}
