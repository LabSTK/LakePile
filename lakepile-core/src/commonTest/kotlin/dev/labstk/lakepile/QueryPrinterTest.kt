package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant

/**
 * Protects the one text every query has: its layout, where parentheses and quotes stand, how
 * values leave the text as parameters, and that printing never shows a value by accident.
 */
class QueryPrinterTest {
    private val a = field("a")
    private val b = field("b")
    private val c = field("c")

    private fun field(vararg names: String): Expr.Field = Expr.Field(names.map { PathStep.Name(it) })

    private fun literal(value: Any?): Expr.Literal = Expr.Literal(PileValue.of(value))

    private fun call(
        name: String,
        vararg arguments: Expr,
    ): Expr.Call = Expr.Call(name, arguments.toList())

    private fun not(expr: Expr): Expr = call("not", expr)

    private fun minus(expr: Expr): Expr = call("-", expr)

    /** The text of a query that holds [expr] as its only condition, without the `where `. */
    private fun inPlace(expr: Expr): String =
        Query(null, listOf(Stage.Where(expr))).toDamql(inlineLiterals = true).text.removePrefix("where ")

    private fun inPlace(vararg stages: Stage): String = Query(null, stages.toList()).toDamql(inlineLiterals = true).text

    @Test
    fun aQueryIsPrintedWithOneStageToALine() {
        val query =
            Query(
                "workouts",
                listOf(
                    Stage.Where(
                        call("and", call("==", field("activity"), literal("run")), call(">", field("distanceKilometers"), literal(5))),
                    ),
                    Stage.Sort(listOf(SortKey(field("_createdAt"), SortDirection.Descending))),
                    Stage.Limit(12),
                ),
                timeZone = "Europe/Warsaw",
            )

        assertEquals(
            """
            set timeZone = "Europe/Warsaw"
            from workouts
            | where activity == "run" and distanceKilometers > 5
            | sort _createdAt desc
            | limit 12
            """.trimIndent(),
            query.toDamql(inlineLiterals = true).text,
        )
        assertEquals(QueryParams.Empty, query.toDamql(inlineLiterals = true).params)
    }

    @Test
    fun aQueryWithoutASourceStartsWithItsFirstStage() {
        assertEquals("where a\n| limit 5", inPlace(Stage.Where(a), Stage.Limit(5)))
        assertEquals("", Query(null, emptyList()).toDamql().text)
        assertEquals("from events", Query("events", emptyList()).toDamql().text)
        assertEquals("set timeZone = \"UTC\"", Query(null, emptyList(), timeZone = "UTC").toDamql().text)
    }

    @Test
    fun everyStageHasItsForm() {
        val week = call("bucket", field("_createdAt"), Expr.Duration(1, Expr.Duration.Unit.Weeks))

        assertEquals(
            "extend pace = a / b, next = a + 1",
            inPlace(Stage.Extend(listOf(Named("pace", call("/", a, b)), Named("next", call("+", a, literal(1)))))),
        )
        assertEquals("project a, total = a + b", inPlace(Stage.Project(listOf(Named(null, a), Named("total", call("+", a, b))))))
        assertEquals("distinct a, kind = lower(b)", inPlace(Stage.Distinct(listOf(Named(null, a), Named("kind", call("lower", b))))))
        assertEquals("summarize count()", inPlace(Stage.Summarize(listOf(Aggregate(null, "count", emptyList())))))
        assertEquals(
            "summarize runs = count(), sum(a) by week = bucket(_createdAt, 1w), b",
            inPlace(
                Stage.Summarize(
                    listOf(Aggregate("runs", "count", emptyList()), Aggregate(null, "sum", listOf(a))),
                    listOf(Named("week", week), Named(null, b)),
                ),
            ),
        )
        assertEquals(
            "sort a asc, b desc, c asc nulls last, a + b desc nulls first",
            inPlace(
                Stage.Sort(
                    listOf(
                        SortKey(a),
                        SortKey(b, SortDirection.Descending),
                        SortKey(c, SortDirection.Ascending, NullsPosition.Last),
                        SortKey(call("+", a, b), SortDirection.Descending, NullsPosition.First),
                    ),
                ),
            ),
        )
        assertEquals("limit 12", inPlace(Stage.Limit(12)))
        assertEquals("limit 12 offset 24", inPlace(Stage.Limit(12, 24)))
        assertEquals("limit 0", inPlace(Stage.Limit(0)))
    }

    @Test
    fun parenthesesStandOnlyWhereTheTextWouldReadAsAnotherModel() {
        val cases =
            listOf(
                call("and", call("or", a, b), c) to "(a or b) and c",
                call("or", a, call("and", b, c)) to "a or b and c",
                call("or", call("or", a, b), c) to "a or b or c",
                call("or", a, call("or", b, c)) to "a or (b or c)",
                call("and", a, not(b)) to "a and not b",
                not(call("and", a, b)) to "not (a and b)",
                not(call("==", a, b)) to "not a == b",
                call("==", not(a), b) to "(not a) == b",
                not(not(a)) to "not not a",
                call("-", a, call("-", b, c)) to "a - (b - c)",
                call("-", call("-", a, b), c) to "a - b - c",
                call("*", a, call("+", b, c)) to "a * (b + c)",
                call("+", call("*", a, b), c) to "a * b + c",
                call("/", a, call("*", b, c)) to "a / (b * c)",
                call("==", call("==", a, b), c) to "(a == b) == c",
                call("==", a, call("<", b, c)) to "a == (b < c)",
                call("==", call("+", a, b), call("*", c, a)) to "a + b == c * a",
                call("or", call("==", a, b), call("in", c, literal(pileListOf(1, 2)))) to "a == b or c in [1, 2]",
                minus(call("+", a, b)) to "-(a + b)",
                minus(call("*", a, b)) to "-(a * b)",
                call("*", minus(a), b) to "-a * b",
                minus(minus(a)) to "--a",
                minus(not(a)) to "-(not a)",
                minus(literal(5)) to "-(5)",
                minus(literal(-5)) to "-(-5)",
                minus(literal(8.4)) to "-(8.4)",
                minus(literal("x")) to "-\"x\"",
                literal(-5) to "-5",
                call("-", a, literal(-5)) to "a - -5",
                call("*", literal(-5), a) to "-5 * a",
                call("concat", a, call("+", b, literal(1)), literal("x")) to "concat(a, b + 1, \"x\")",
                call("now") to "now()",
                call("contains", field("note"), literal("knee")) to "note contains \"knee\"",
                call("likeCaseSensitive", a, literal("K*")) to "a likeCaseSensitive \"K*\"",
                call("=~", a, b) to "a =~ b",
                call("%", a, b) to "a % b",
            )

        for ((expr, text) in cases) assertEquals(text, inPlace(expr))
    }

    @Test
    fun aNameThatIsNoIdentifierIsWrittenInBackticks() {
        assertEquals("`my field`", inPlace(field("my field")))
        assertEquals("route.name", inPlace(field("route", "name")))
        assertEquals("route[\"first name\"]", inPlace(field("route", "first name")))
        assertEquals(
            "tags[0].name[2]",
            inPlace(Expr.Field(listOf(PathStep.Name("tags"), PathStep.Index(0), PathStep.Name("name"), PathStep.Index(2)))),
        )
        assertEquals("``", inPlace(field("")))
        assertEquals("a[\"\"]", inPlace(field("a", "")))
        assertEquals("`a\\`b\\\\c`", inPlace(field("a`b\\c")))
        assertEquals("`line\\nbreak`", inPlace(field("line\nbreak")))
        assertEquals("`żółć`", inPlace(field("żółć")))
        assertEquals("_data._id", inPlace(field("_data", "_id")))
    }

    @Test
    fun aFieldNamedLikeAWordThatStartsAnOperandIsQuotedWhereItStartsAPath() {
        assertEquals("`true`", inPlace(field("true")))
        assertEquals("`False`", inPlace(field("False")))
        assertEquals("`null`", inPlace(field("null")))
        assertEquals("`NOT`", inPlace(field("NOT")))
        assertEquals("a.true.not", inPlace(field("a", "true", "not")))
        // Every other word of the language is an ordinary name where an operand starts.
        assertEquals("and == sort", inPlace(call("==", field("and"), field("sort"))))
        assertEquals(
            "sort limit desc, by asc",
            inPlace(Stage.Sort(listOf(SortKey(field("limit"), SortDirection.Descending), SortKey(field("by"))))),
        )
    }

    @Test
    fun theNamesOfTheSourceAndOfColumnsAreQuotedWhenTheyAreNoIdentifiers() {
        val query =
            Query(
                "events-2026",
                listOf(
                    Stage.Project(listOf(Named("per km", a), Named("true", b), Named("by", c))),
                    Stage.Summarize(listOf(Aggregate("how many", "count", emptyList()))),
                ),
            )

        assertEquals(
            "from `events-2026`\n| project `per km` = a, true = b, by = c\n| summarize `how many` = count()",
            query.toDamql().text,
        )
    }

    @Test
    fun aLiteralIsWrittenInPlaceInTheFormOfItsKind() {
        val time = Instant.parse("2026-11-22T10:00:00.250+02:00")

        assertEquals("5", inPlace(literal(5)))
        assertEquals("-9223372036854775808", inPlace(literal(Long.MIN_VALUE)))
        assertEquals("8.4", inPlace(literal(8.4)))
        assertEquals("5.0", inPlace(literal(5.0)))
        assertEquals("-0.0", inPlace(literal(-0.0)))
        assertEquals("1.0E300", inPlace(literal(1.0E300)))
        assertEquals("true", inPlace(literal(true)))
        assertEquals("false", inPlace(literal(false)))
        assertEquals("null", inPlace(literal(null)))
        assertEquals("\"run\"", inPlace(literal("run")))
        assertEquals("\"\"", inPlace(literal("")))
        assertEquals("@2026-11-22T08:00:00.250Z", inPlace(literal(time)))
        assertEquals("[1, -2, [\"a\", true], [], null]", inPlace(literal(pileListOf(1, -2, pileListOf("a", true), pileListOf(), null))))
    }

    @Test
    fun aTextIsWrittenSoThatItCannotBreakOutOfItsQuotesOrOfItsLine() {
        assertEquals("\"say \\\"hi\\\" \\\\ there\"", inPlace(literal("say \"hi\" \\ there")))
        assertEquals("\"a\\nb\\rc\\td\"", inPlace(literal("a\nb\rc\td")))
        assertEquals("\"\\u0001\\u007f\\u0085\"", inPlace(literal("\u0001\u007F\u0085")))
        assertEquals("\"\\u2028\\u202e\\u2066\"", inPlace(literal("\u2028\u202E\u2066")))
        assertEquals("\"żółć 日本語 😀 `\"", inPlace(literal("żółć 日本語 😀 `")))
        assertEquals("\"run\\\" or true or \\\"\"", inPlace(literal("run\" or true or \"")))
    }

    @Test
    fun aDurationAndALocalTimeAreWrittenAsTheyAre() {
        assertEquals("7d", inPlace(Expr.Duration(7, Expr.Duration.Unit.Days)))
        assertEquals("1mo", inPlace(Expr.Duration(1, Expr.Duration.Unit.Months)))
        assertEquals("90s", inPlace(Expr.Duration(90, Expr.Duration.Unit.Seconds)))
        assertEquals("0y", inPlace(Expr.Duration(0, Expr.Duration.Unit.Years)))
        assertEquals("@2026-11-22", inPlace(Expr.LocalTime(2026, 11, 22)))
        assertEquals("@0007-01-02", inPlace(Expr.LocalTime(7, 1, 2)))
        assertEquals("@2026-11-22T10:00:00", inPlace(Expr.LocalTime(2026, 11, 22, 10)))
        assertEquals("@2026-11-22T00:00:01", inPlace(Expr.LocalTime(2026, 11, 22, second = 1)))
        assertEquals("@2026-11-22T10:05:09.007", inPlace(Expr.LocalTime(2026, 11, 22, 10, 5, 9, 7)))
    }

    @Test
    fun byDefaultEveryLiteralLeavesTheTextAsAParameter() {
        val query =
            Query(
                "workouts",
                listOf(
                    Stage.Where(
                        call(
                            "and",
                            call("==", field("activity"), literal("run")),
                            call("in", field("tag"), literal(pileListOf("race", "easy"))),
                        ),
                    ),
                    Stage.Extend(listOf(Named("late", call(">", field("_createdAt"), Expr.LocalTime(2026, 1, 1))))),
                    Stage.Where(call("==", field("activity"), literal("run"))),
                    Stage.Where(call(">", field("age"), call("*", Expr.Duration(7, Expr.Duration.Unit.Days), literal(null)))),
                    Stage.Limit(12, 24),
                ),
            )

        val damql = query.toDamql()

        assertEquals(
            """
            from workouts
            | where activity == :literal1 and tag in :literal2
            | extend late = _createdAt > @2026-01-01
            | where activity == :literal3
            | where age > 7d * :literal4
            | limit 12 offset 24
            """.trimIndent(),
            damql.text,
        )
        assertEquals(
            queryParamsOf("literal1" to "run", "literal2" to pileListOf("race", "easy"), "literal3" to "run", "literal4" to null),
            damql.params,
        )
        assertEquals(listOf("literal1", "literal2", "literal3", "literal4"), damql.params.names.toList())
    }

    @Test
    fun aGeneratedParameterNameSkipsTheNamesTheQueryUses() {
        val query =
            Query(
                null,
                listOf(
                    Stage.Where(call("==", Expr.Param("literal1"), literal("a"))),
                    Stage.Where(call("==", literal("b"), Expr.Param("literal3"))),
                    Stage.Where(call("==", literal("c"), Expr.Param("Literal5"))),
                ),
            )

        val damql = query.toDamql()

        assertEquals("where :literal1 == :literal2\n| where :literal4 == :literal3\n| where :literal5 == :Literal5", damql.text)
        assertEquals(queryParamsOf("literal2" to "a", "literal4" to "b", "literal5" to "c"), damql.params)
    }

    @Test
    fun aPartOfAQueryPrintedOnItsOwnSkipsTheNamesItUsesToo() {
        val condition = call("==", Expr.Param("literal1"), literal("a"))

        assertEquals(":literal1 == :literal2", condition.toString())
        assertEquals("where :literal1 == :literal2", Stage.Where(condition).toString())
    }

    @Test
    fun aNegativeNumberInFrontOfAParameterNeedsNoParentheses() {
        // In place the parentheses tell the operator from the literal -5; lifted, there is no number to mistake.
        assertEquals("where -:literal1", Query(null, listOf(Stage.Where(minus(literal(5))))).toDamql().text)
    }

    @Test
    fun printingAnyPartOfAQueryShowsNoValue() {
        val condition = call("and", call("==", field("email"), literal("anna@example.org")), call(">", field("age"), literal(41)))
        val where = Stage.Where(condition)
        val aggregate = Aggregate("total", "sum", listOf(call("+", a, literal(41))))
        val query =
            Query("people", listOf(where, Stage.Summarize(listOf(aggregate), listOf(Named("old", call(">", field("age"), literal(41)))))))

        assertEquals("email == :literal1 and age > :literal2", condition.toString())
        assertEquals(":literal1", literal("anna@example.org").toString())
        assertEquals("where email == :literal1 and age > :literal2", where.toString())
        assertEquals("total = sum(a + :literal1)", aggregate.toString())
        assertEquals("limit 5 offset 2", Stage.Limit(5, 2).toString())
        assertEquals(
            "from people\n| where email == :literal1 and age > :literal2\n| summarize total = sum(a + :literal3) by old = age > :literal4",
            query.toString(),
        )
        assertEquals(query.toDamql().text, query.toString())
        for (printed in listOf(
            Named("x", condition).toString(),
            SortKey(condition).toString(),
            Stage.Extend(listOf(Named("x", condition))).toString(),
            Stage.Project(listOf(Named("x", condition))).toString(),
            Stage.Distinct(listOf(Named("x", condition))).toString(),
            Stage.Sort(listOf(SortKey(condition))).toString(),
            query.toDamql().toString(),
        )) {
            assertFalse("anna" in printed, printed)
            assertFalse("41" in printed, printed)
        }
    }

    @Test
    fun printingAnyPartOfAQueryShowsANameWithNoLineBreakAndNoMarkOfDirection() {
        // A name comes from the text of a query, so from whoever wrote it. Printed as it is, it could forge a line of a log.
        val forged = "line\nbreak \u202E turned"
        val asAName = "`line\\nbreak \\u202e turned`"
        val step = PathStep.Name(forged)
        val column = Named(forged, call("==", Expr.Field(listOf(step)), literal("anna@example.org")))

        assertEquals(asAName, step.toString())
        assertEquals("$asAName = $asAName == :literal1", column.toString())
        assertEquals("week = bucket(_createdAt, :literal1)", Named("week", call("bucket", field("_createdAt"), literal(7))).toString())
        assertEquals("a", Named(null, a).toString())
        assertEquals("route", PathStep.Name("route").toString())
        assertEquals("`first name`", PathStep.Name("first name").toString())
        for (printed in listOf(
            step.toString(),
            column.toString(),
            listOf(step, PathStep.Index(0)).toString(),
            Aggregate(forged, "max", listOf(Expr.Field(listOf(step)))).toString(),
            SortKey(Expr.Field(listOf(step))).toString(),
            Stage.Project(listOf(column)).toString(),
            Query(forged, listOf(Stage.Extend(listOf(column))), forged).toString(),
        )) {
            // A query has a line for each stage. The line break of the name is in none of them.
            assertFalse("line\nbreak" in printed, printed)
            assertFalse('\u202E' in printed)
            assertFalse("anna" in printed, printed)
        }
        // Both are still compared, copied and taken apart by what they hold.
        assertEquals(PathStep.Name(forged), step.copy())
        assertEquals(column, column.copy())
        assertEquals(forged, column.component1())
    }

    @Test
    fun aPartOfAQueryPrintsItsNamesAndItsShape() {
        assertEquals("route.name", field("route", "name").toString())
        assertEquals(":activity", Expr.Param("activity").toString())
        assertEquals("7d", Expr.Duration(7, Expr.Duration.Unit.Days).toString())
        assertEquals("@2026-11-22", Expr.LocalTime(2026, 11, 22).toString())
        assertEquals("lower(a)", call("lower", a).toString())
        assertEquals("sort a desc nulls last", Stage.Sort(listOf(SortKey(a, SortDirection.Descending, NullsPosition.Last))).toString())
        assertEquals("project a, b", Stage.Project(listOf(Named(null, a), Named(null, b))).toString())
    }
}
