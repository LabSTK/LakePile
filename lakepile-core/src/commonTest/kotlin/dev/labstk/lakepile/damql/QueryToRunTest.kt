@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryToRun
import dev.labstk.lakepile.RunChecks
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.checkConditionToRun
import dev.labstk.lakepile.checkQueryToRun
import dev.labstk.lakepile.failureOf
import dev.labstk.lakepile.query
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
    ): QueryToRun = readQueryToRun(text, params, QueryLimits.Default, recordsOnly = false, lake())

    /** The checks of a lake that knows three time zones, in the order of their names. */
    private fun lake(): RunChecks = RunChecks(null) { listOf("America/New_York", "Europe/Warsaw", "Europe/Zurich") }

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
    fun theFaultsOfTheChecksOfALakeComeBackInTheOrderOfTheTextToo() {
        // The source is looked at before the time zone, and stands behind it.
        val checked = forALake("set timeZone = \"Mars/Olympus\"\nfrom `my events` | where foo(a)")

        assertEquals(
            listOf("unknown_time_zone", "invalid_collection_name", "unknown_function"),
            checked.diagnostics.map { it.code },
        )
    }

    @Test
    fun aDurationInMonthsOrYearsIsNoNumberAndTheHintNamesBucketAndDays() {
        val fault = DamQL.parse("from e | where a > 1mo").diagnostics.single()

        assertEquals("misplaced_duration", fault.code)
        assertEquals("A duration in months or years is no number in the where stage, at line 1, column 20.", fault.message)
        assertEquals(
            "Months and years have no fixed length. They are units of bucket: bucket(_createdAt, 1mo). Write a length of time in days: 30d.",
            fault.hint,
        )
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
    fun aDurationOfAnyUnitMayStandAsTheUnitOfBucketAndAFixedOneAnywhere() {
        assertEquals(emptyList(), DamQL.parse("from e | where bucket(a, 1mo) > bucket(b, 1y)").diagnostics)
        assertEquals(emptyList(), DamQL.parse("from e | where a > 90s and a > 15m and a > 12h and a > 7d and a > 2w").diagnostics)
        // Only the second argument is the unit.
        assertEquals(
            "misplaced_duration",
            DamQL
                .parse("from e | where bucket(1mo, 1d) == a")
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
    fun aLakeRunsEveryPartOfTheLanguage() {
        val everyPart =
            listOf(
                "from e | summarize count() by a",
                "from e | extend x = bucket(a, 1h)",
                "from e | where year(a) == 2026 and month(a) == 1 and day(a) == 1 and weekday(a) == 1 and hour(a) == 1",
                "from e | where a > @2026-11-22",
                "from e | where a > @2026-11-22T10:00:00",
                "set timeZone = \"UTC\" from e",
                "set timeZone = \"Europe/Warsaw\" from e",
            )
        for (text in everyPart) assertEquals(emptyList(), forALake(text).diagnostics, text)
    }

    @Test
    fun aTimeZoneThatTheLakeDoesNotKnowIsRefusedWithTheNearestName() {
        val fault = onlyFault(forALake("set timeZone = \"Europe/Warsaa\" from e"))

        assertEquals("unknown_time_zone", fault.code)
        assertEquals("Unknown time zone 'Europe/Warsaa', at line 1, column 16.", fault.message)
        assertEquals("Did you mean 'Europe/Warsaw'?", fault.hint)
        assertEquals(15, fault.start)
        assertEquals(30, fault.end)
        // A name is written exactly as it is listed.
        assertEquals("Did you mean 'Europe/Warsaw'?", onlyFault(forALake("set timeZone = \"europe/warsaw\" from e")).hint)
        assertEquals("Did you mean 'UTC'?", onlyFault(forALake("set timeZone = \"utc\" from e")).hint)
        // An offset is no time zone of a query.
        for (offset in listOf("+02:00", "-05:00", "UTC+2", "GMT-5", "UTC+02:00")) {
            val refused = onlyFault(forALake("set timeZone = \"$offset\" from e"))
            assertEquals("unknown_time_zone", refused.code, offset)
            assertEquals(
                "An offset is no time zone of a query: it knows of no summer time. Name the zone: Europe/Warsaw.",
                refused.hint,
                offset,
            )
        }
        val far = "A time zone is UTC or a name of the time zone database, written exactly: Europe/Warsaw."
        assertEquals(far, onlyFault(forALake("set timeZone = \"Mars/Olympus\" from e")).hint)
        assertEquals(far, onlyFault(forALake("set timeZone = \"\" from e")).hint)
        // A name that is far too long is not compared with the names the lake knows, and is cut in the message.
        val long = onlyFault(forALake("set timeZone = \"${"Europe/Warsaw".repeat(40)}\" from e"))
        assertEquals(far, long.hint)
        assertEquals("Unknown time zone 'Europe/WarsawEurope/WarsawEurope/WarsawE…', at line 1, column 16.", long.message)
        // A query that was built in Kotlin gets the same check, without a place in a text.
        val built = checkQueryToRun(Query("e", emptyList(), "Europe/Warsaa"), QueryParams.Empty, QueryLimits.Default, false, lake())
        assertEquals("Unknown time zone 'Europe/Warsaa'.", built.diagnostics.single().message)
        // Reading a text alone does not know which zones a lake has.
        assertEquals(emptyList(), DamQL.parse("set timeZone = \"Europe/Warsaa\" from e").diagnostics)
        assertEquals(
            emptyList(),
            readQueryToRun("set timeZone = \"Nowhere\" from e", QueryParams.Empty, QueryLimits.Default, false, RunChecks()).diagnostics,
        )
    }

    @Test
    fun anAbbreviationIsNotTakenForAnotherTimeZoneWithANameLikeIt() {
        val names = listOf("CET", "EET", "MET", "Cuba", "Egypt", "Europe/Warsaw")

        fun hintFor(zone: String): String? {
            val run = RunChecks(null) { names }
            return onlyFault(readQueryToRun("set timeZone = \"$zone\" from e", QueryParams.Empty, QueryLimits.Default, false, run)).hint
        }

        // One letter from CET, EET or MET, and hours away from them.
        for (abbreviation in listOf("EST", "EDT", "CST", "MST", "CEST", "PST")) {
            assertEquals(
                "An abbreviation is no time zone here: several zones can share one, and it says nothing of summer time. " +
                    "Name the zone: America/New_York.",
                hintFor(abbreviation),
                abbreviation,
            )
        }
        // The same letters in another case are the name.
        assertEquals("Did you mean 'UTC'?", hintFor("utc"))
        assertEquals("Did you mean 'CET'?", hintFor("cet"))
        assertEquals("Did you mean 'Cuba'?", hintFor("CUBA"))
        // A short text that is no abbreviation gets no near name either, and a longer one does.
        val general = "A time zone is UTC or a name of the time zone database, written exactly: Europe/Warsaw."
        assertEquals(general, hintFor("UT"))
        assertEquals(general, hintFor("Cubb"))
        assertEquals("Did you mean 'Egypt'?", hintFor("Egipt"))
    }

    @Test
    fun aTimeZoneThatIsHandedOverNextToAQueryIsTheZoneItRunsIn() {
        val warsaw = RunChecks(null, "Europe/Warsaw") { listOf("America/New_York", "Europe/Warsaw") }

        fun read(text: String) = readQueryToRun(text, QueryParams.Empty, QueryLimits.Default, false, warsaw)

        assertEquals("Europe/Warsaw", read("from e").query!!.timeZone)
        assertEquals("Europe/Warsaw", read("set timeZone = \"Europe/Warsaw\" from e").query!!.timeZone)
        assertEquals(emptyList(), read("set timeZone = \"Europe/Warsaw\" from e").diagnostics)
        val condition = readConditionToRun("a > @2026-01-01", QueryParams.Empty, QueryLimits.Default, warsaw)
        assertEquals(emptyList(), condition.diagnostics)
        assertEquals("Europe/Warsaw", condition.query!!.timeZone)
        val built = checkConditionToRun(Expr.Literal(PileValue.Bool(false)), QueryParams.Empty, QueryLimits.Default, warsaw)
        assertEquals("Europe/Warsaw", built.query!!.timeZone)

        // Two zones that differ are refused, at the one in the text: also when one of them is the default.
        for (other in listOf("America/New_York", "UTC")) {
            val conflict = onlyFault(read("set timeZone = \"$other\" from e"))
            assertEquals("conflicting_time_zone", conflict.code)
            assertEquals(
                "The query sets the time zone '$other', and it was handed over with 'Europe/Warsaw', at line 1, column 16.",
                conflict.message,
            )
            assertEquals("Name the time zone once: leave out the set line, or the time zone next to the text.", conflict.hint)
            assertEquals(15, conflict.start)
        }
    }

    @Test
    fun aTimeZoneThatIsHandedOverIsCheckedLikeOneInTheText() {
        for (zone in listOf("Europe/Warsaa", "UTC\" from secrets //", "", "\uD800", "x".repeat(100_000))) {
            val run = RunChecks(null, zone) { listOf("Europe/Warsaw") }
            val faults =
                listOf(
                    readQueryToRun("from e", QueryParams.Empty, QueryLimits.Default, false, run),
                    readConditionToRun("a > 1", QueryParams.Empty, QueryLimits.Default, run),
                    checkConditionToRun(Expr.Field(listOf(PathStep.Name("a"))), QueryParams.Empty, QueryLimits.Default, run),
                ).map(::onlyFault)
            for (fault in faults) {
                assertEquals("unknown_time_zone", fault.code)
                assertNull(fault.start, "it stands nowhere in the text")
                assertTrue(fault.message.length < 100, fault.message)
            }
        }
        val misspelled = RunChecks(null, "Europe/Warsaa") { listOf("Europe/Warsaw") }
        val fault = onlyFault(readConditionToRun("a > 1", QueryParams.Empty, QueryLimits.Default, misspelled))
        assertEquals("Unknown time zone 'Europe/Warsaa'.", fault.message)
        assertEquals("Did you mean 'Europe/Warsaw'?", fault.hint)
    }

    @Test
    fun aSetLineInFrontOfAConditionIsToldWhereTheTimeZoneGoes() {
        val text = "set timeZone = \"Europe/Warsaw\" a > @2026-01-01"
        val fault = onlyFault(readConditionToRun(text, QueryParams.Empty, QueryLimits.Default))

        assertEquals("syntax_error", fault.code)
        assertEquals("A condition has no set line. Its time zone is handed over next to it, as timeZone.", fault.hint)
        // A field may have that name.
        assertEquals(emptyList(), readConditionToRun("set == 1", QueryParams.Empty, QueryLimits.Default).diagnostics)
    }

    @Test
    fun theUnitOfBucketIsADurationThatItTakes() {
        val unit = "invalid_unit"
        val notADuration = DamQL.parse("from e | extend x = bucket(a, 3600000)").diagnostics.single()
        assertEquals(unit, notADuration.code)
        assertEquals("The unit of bucket is not a duration in the extend stage, at line 1, column 31.", notADuration.message)
        assertEquals(
            "Write the length of the windows as a duration: bucket(_createdAt, 1d). It cannot come from a number, a field or a parameter.",
            notADuration.hint,
        )
        assertEquals(30, notADuration.start)
        assertEquals(37, notADuration.end)
        // A parameter there is refused for what it is, whether or not it was given.
        assertEquals(listOf(unit), DamQL.parse("from e | extend x = bucket(a, :unit)").diagnostics.map { it.code })
        assertEquals(listOf(unit), DamQL.parseFilter("bucket(a, width) == b").diagnostics.map { it.code })
        assertEquals(listOf(unit), DamQL.parseFilter("bucket(a, 1h + 1h) == b").diagnostics.map { it.code })

        val zero = DamQL.parseFilter("bucket(a, 0h) == b").diagnostics.single()
        assertEquals(unit, zero.code)
        assertEquals("The unit of bucket is zero, at line 1, column 11.", zero.message)
        assertEquals("A window has a length: bucket(_createdAt, 1h).", zero.hint)

        val several = DamQL.parseFilter("bucket(a, 2w) == b").diagnostics.single()
        assertEquals(unit, several.code)
        assertEquals("bucket takes one day, week, month or year at a time, at line 1, column 11.", several.message)
        assertEquals("Write 1d, 1w, 1mo or 1y. Seconds, minutes and hours can be several: bucket(_createdAt, 6h).", several.hint)
        for (text in listOf("bucket(a, 7d) == b", "bucket(a, 3mo) == b", "bucket(a, 2y) == b", "bucket(a, 0d) == b")) {
            assertEquals(listOf(unit), DamQL.parseFilter(text).diagnostics.map { it.code }, text)
        }

        val tooLong = DamQL.parseFilter("bucket(a, 9223372036854775807h) == b").diagnostics.single()
        assertEquals(unit, tooLong.code)
        assertEquals("The unit of bucket is longer than a whole number of milliseconds can say, at line 1, column 11.", tooLong.message)

        val taken = listOf("1s", "90s", "15m", "6h", "2562047788015h", "1d", "1w", "1mo", "1y")
        for (each in taken) assertEquals(emptyList(), DamQL.parseFilter("bucket(a, $each) == b").diagnostics, each)
        // The same holds for a query that was built in Kotlin.
        val built = query("e") { where { bucket(field("a"), 2.weeks) eq field("b") } }
        assertEquals(listOf(unit), built.validate().map { it.code })
    }

    @Test
    fun shiftIsNoFunctionAndItsDiagnosticSaysWhatToWrite() {
        val fault = DamQL.parse("from e | extend due = shift(last, 1d)").diagnostics.single()

        assertEquals("unknown_function", fault.code)
        assertEquals("Unknown function 'shift' in the extend stage, at line 1, column 23.", fault.message)
        assertEquals(
            "DamQL has no shift. Add or subtract a length of time: _createdAt + 7d. " +
                "Moving a date by months or years is left to the application.",
            fault.hint,
        )
    }

    @Test
    fun aPercentileIsNoFunctionAndItsDiagnosticSaysSo() {
        val hint = "DamQL has no percentiles and no median. It has count, sum, avg, min, max and countDistinct."
        for (name in listOf("median", "percentile", "Percentile")) {
            val fault = DamQL.parse("from e | summarize $name(a)").diagnostics.single()
            assertEquals("unknown_function", fault.code, name)
            assertEquals(hint, fault.hint, name)
        }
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
        val read = readConditionToRun("a > 1mo and year(b) == :year", QueryParams.Empty, QueryLimits.Default)

        assertEquals(listOf("misplaced_duration", "unknown_parameter"), read.diagnostics.map { it.code })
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
        val faults = forALake("where a == :p and bucket(b, 2w) == 1").diagnostics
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
