package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryDslPairs
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.pileListOf
import dev.labstk.lakepile.queryParamsOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Protects the reading of DamQL text: every form of the grammar gives the model it stands for,
 * and text that is no query gives one diagnostic and no model.
 */
class DamqlParserTest {
    private fun read(
        text: String,
        params: QueryParams? = null,
        recordsOnly: Boolean = false,
    ): ParseResult = parseQuery(text, params, QueryLimits.Default, recordsOnly)

    private fun query(text: String): Query {
        val result = read(text)
        assertEquals(emptyList(), result.diagnostics, "diagnostics for <$text>")
        return assertNotNull(result.query, "no query for <$text>")
    }

    /** The text of the query as the printer writes it, values in place. */
    private fun canonical(text: String): String = query(text).toDamql(inlineLiterals = true).text

    private fun condition(text: String): Expr = (query("where $text").stages.single() as Stage.Where).condition

    /** The one diagnostic of a text that is no query. */
    private fun fault(text: String): Diagnostic {
        val result = read(text)
        assertNull(result.query, "a query for <$text>")
        assertEquals(1, result.diagnostics.size, "one diagnostic for <$text>, got ${result.diagnostics}")
        return result.diagnostics.single()
    }

    /** The one diagnostic of a text that reads as a query and has something wrong with it. */
    private fun finding(
        text: String,
        params: QueryParams? = null,
        recordsOnly: Boolean = false,
    ): Diagnostic {
        val result = read(text, params, recordsOnly)
        assertNotNull(result.query, "no query for <$text>: ${result.diagnostics}")
        assertEquals(1, result.diagnostics.size, "one diagnostic for <$text>, got ${result.diagnostics}")
        return result.diagnostics.single()
    }

    private fun marked(
        text: String,
        diagnostic: Diagnostic,
    ): String = text.substring(assertNotNull(diagnostic.start), assertNotNull(diagnostic.end))

    @Test
    fun everyTextOfTheBuildersReadsAsTheQueryThatWasBuilt() {
        for ((built, text) in QueryDslPairs.all) assertEquals(built, query(text), text)
    }

    @Test
    fun theCanonicalTextOfAQueryReadsBackAsItself() {
        for ((_, text) in QueryDslPairs.all) assertEquals(text, canonical(text))
    }

    @Test
    fun theWordsOfTheLanguageAreReadInAnyLetterCase() {
        val shouted =
            """
            SET TIMEZONE = "UTC"
            FROM events
            | WHERE a == TRUE AND NOT b OR c IN [1] OR d CONTAINS "x" OR e STARTSWITH Null
            | EXTEND x = LOWER(a), y = Concat(a, FALSE)
            | PROJECT a, b
            | SUMMARIZE COUNT(), CountDistinct(a) BY a, b
            | SORT a DESC NULLS LAST, b ASC Nulls First
            | LIMIT 1 OFFSET 2
            | DISTINCT a
            """.trimIndent()

        assertEquals(
            """
            set timeZone = "UTC"
            from events
            | where a == true and not b or c in [1] or d contains "x" or e startsWith null
            | extend x = lower(a), y = concat(a, false)
            | project a, b
            | summarize count(), countDistinct(a) by a, b
            | sort a desc nulls last, b asc nulls first
            | limit 1 offset 2
            | distinct a
            """.trimIndent(),
            canonical(shouted),
        )
    }

    @Test
    fun whatAnAuthorNamesIsTakenExactlyAsWritten() {
        assertNotEquals(query("from Events | where Activity == :Kind"), query("from events | where activity == :kind"))
        assertEquals("from Events\n| where Activity == :Kind", canonical("from Events | where Activity == :Kind"))
        // A function the language does not know keeps its spelling, and is reported by the checks.
        assertEquals("unknown_function", finding("where SoundsLike(a)").code)
    }

    @Test
    fun aWordOfTheLanguageIsAnOrdinaryNameWhereItCannotStandAsAWord() {
        val text =
            """
            from from
            | where where == 1 and sort != by and and == or
            | sort limit desc, asc asc, desc desc, nulls asc nulls last
            | project by = by, offset, set, from, first, last, contains, limit
            | summarize by = count(), count(by) by in = contains, limit
            | extend like = in, where = by
            | where like.true == limit.limit.not
            """.trimIndent()

        assertEquals(text, canonical(text))
        assertEquals(Expr.Field(listOf(PathStep.Name("true"))), condition("`true`"))
        assertEquals(Expr.Field(listOf(PathStep.Name("not"))), condition("`not`"))
        assertEquals("`not` == `NULL`", canonical("where `not` == `NULL`").removePrefix("where "))
    }

    @Test
    fun aQueryCanLeaveItsSourceOutAndAnEmptyTextIsTheEmptyQuery() {
        assertEquals(Query(null, listOf(Stage.Limit(5))), query("limit 5"))
        assertEquals("where a == 1\n| limit 5", canonical("where a == 1 | limit 5"))
        assertEquals(Query(null, emptyList()), query(""))
        assertEquals(Query(null, emptyList()), query("  \n// nothing here\n"))
        assertEquals(Query(null, emptyList(), timeZone = "UTC"), query("set timeZone = \"UTC\""))
        assertEquals(Query("events", emptyList()), query("from events"))
        assertEquals(Query("events-2026.archive", emptyList()), query("from `events-2026.archive`"))
        assertEquals(
            Query("events", listOf(Stage.Limit(1)), timeZone = "Europe/Warsaw"),
            query("set timeZone = \"Europe/Warsaw\" from events | limit 1"),
        )
    }

    @Test
    fun aMinusInFrontOfANumberMakesANegativeLiteral() {
        fun literal(value: Any?): Expr = Expr.Literal(PileValue.of(value))

        fun minus(expr: Expr): Expr = Expr.Call("-", listOf(expr))
        val a = Expr.Field(listOf(PathStep.Name("a")))

        assertEquals(literal(-5), condition("-5"))
        assertEquals(literal(-5), condition("- 5"))
        assertEquals(literal(-8.4), condition("-8.4"))
        assertEquals(literal(-1000.0), condition("-1e3"))
        assertEquals(PileValue.Float(-0.0), (condition("-0.0") as Expr.Literal).value)
        assertEquals(literal(Long.MIN_VALUE), condition("-9223372036854775808"))
        assertEquals(literal(Long.MAX_VALUE), condition("9223372036854775807"))
        assertEquals(minus(literal(5)), condition("-(5)"))
        assertEquals(minus(literal(-5)), condition("--5"))
        assertEquals(minus(literal(-5)), condition("-(-5)"))
        assertEquals(minus(a), condition("-a"))
        assertEquals(minus(Expr.Duration(7, Expr.Duration.Unit.Days)), condition("-7d"))
        assertEquals(Expr.Call("-", listOf(a, literal(5))), condition("a -5"))
        assertEquals(Expr.Call("-", listOf(a, literal(-5))), condition("a - -5"))
        assertEquals(Expr.Call("*", listOf(literal(-5), a)), condition("-5 * a"))

        val tooLarge = fault("where a == 9223372036854775808")
        assertEquals("A whole number that does not fit in 64 bits in the where stage, at line 1, column 12.", tooLarge.message)
    }

    @Test
    fun aListHoldsValuesThatAreWrittenOut() {
        val time = Instant.parse("2026-11-22T10:00:00Z")

        assertEquals(
            Expr.Literal(pileListOf(1, -2.5, "a", true, false, null, pileListOf(time), pileListOf(), -7)),
            condition("[1, -2.5, \"a\", true, FALSE, null, [@2026-11-22T10:00:00Z], [], -7]"),
        )
        assertEquals(Expr.Literal(pileListOf()), condition("[]"))

        val hint =
            "A list holds values that are written out. " +
                "Pass a list that is made when the query runs as one parameter: type in :types."
        for (text in listOf("a in [b]", "a in [:p]", "a in [(1)]", "a in [lower(b)]", "a in [7d]", "a in [not true]")) {
            assertEquals(hint, fault("where $text").hint, text)
        }
        assertEquals("In a list a time has Z or an offset: @2026-11-22T00:00:00Z.", fault("where a in [@2026-11-22]").hint)
        assertEquals("Expected another value.", fault("where a in [1,]").hint)
        assertEquals("Expected ',' or ']'.", fault("where a in [1 2]").hint)
        assertEquals("Unexpected end of the query in the where stage, at line 1, column 14.", fault("where a in [1").message)
    }

    @Test
    fun aPathIsANameAndThenNamesAndPositions() {
        assertEquals(
            Expr.Field(
                listOf(
                    PathStep.Name("a"),
                    PathStep.Name("b"),
                    PathStep.Index(0),
                    PathStep.Name("c d"),
                    PathStep.Name("e"),
                    PathStep.Index(12),
                    PathStep.Name("my field"),
                ),
            ),
            condition("a.b[0][\"c d\"].e[12].`my field`"),
        )
        assertEquals(condition("route.name"), condition("route[\"name\"]"))
        assertEquals(condition("route.name"), condition("route . name"))
        assertEquals(condition("tags[0]"), condition("tags [ 0 ]"))

        assertEquals("Expected a field name.", fault("where a. == 1").hint)
        assertEquals("Expected a position such as [0], or a name such as [\"first name\"].", fault("where a[b] == 1").hint)
        assertEquals("Expected a position such as [0], or a name such as [\"first name\"].", fault("where a[1.5] == 1").hint)
        assertEquals("A position in a list counts from 0.", fault("where a[-1] == 1").hint)
        assertEquals("Expected ']'.", fault("where a[1 == 1").hint)
        assertEquals(
            "A position in a list that is too large in the where stage, at line 1, column 9.",
            fault("where a[99999999999] == 1").message,
        )
    }

    @Test
    fun operatorsBindAsTheirLevelsSay() {
        val same =
            listOf(
                "a or b and c" to "a or (b and c)",
                "a and b or c" to "(a and b) or c",
                "a or b or c" to "(a or b) or c",
                "a and b and c" to "(a and b) and c",
                "not a and b" to "(not a) and b",
                "not a or b" to "(not a) or b",
                "not a == b" to "not (a == b)",
                "not not a" to "not (not a)",
                "a and not b and c" to "(a and (not b)) and c",
                "a == b + c" to "a == (b + c)",
                "a + b == c - d and e" to "((a + b) == (c - d)) and e",
                "a + b * c" to "a + (b * c)",
                "a * b + c" to "(a * b) + c",
                "a - b - c" to "(a - b) - c",
                "a - b + c" to "(a - b) + c",
                "a / b * c % d" to "((a / b) * c) % d",
                "-a * b" to "(-a) * b",
                "-a + b" to "(-a) + b",
                "a * -b" to "a * (-b)",
                "a in [1] or b" to "(a in [1]) or b",
                "a contains b + c" to "a contains (b + c)",
                "a =~ b and c likeCaseSensitive d" to "(a =~ b) and (c likeCaseSensitive d)",
                "lower(a) + b" to "(lower(a)) + b",
                "-a.b" to "-(a.b)",
                "((a))" to "a",
            )

        for ((text, explicit) in same) assertEquals(condition(explicit), condition(text), text)
        assertNotEquals(condition("(a or b) and c"), condition("a or b and c"))
        assertNotEquals(condition("a - (b - c)"), condition("a - b - c"))
    }

    @Test
    fun aComparisonDoesNotChainAndNotDoesNotStandUnderATighterOperator() {
        val chained = fault("where a < b < c")
        assertEquals("Unexpected '<' in the where stage, at line 1, column 13.", chained.message)
        assertEquals("A comparison takes two values. Join two comparisons with and: a < b and b < c.", chained.hint)
        assertEquals(chained.hint, fault("where a == b == c").hint)
        assertEquals(chained.hint, fault("where a == b in [1]").hint)
        assertEquals(condition("(a < b) == c"), condition("(a < b) == c"))

        val not = fault("where a == not b")
        assertEquals("Unexpected 'not' in the where stage, at line 1, column 12.", not.message)
        assertEquals("Put the part with not in parentheses: a == (not b).", not.hint)
        assertEquals(not.hint, fault("where a + not b").hint)
        assertEquals(not.hint, fault("where -not b").hint)
    }

    @Test
    fun aCallIsAFunctionNameDirectlyFollowedByItsArguments() {
        assertEquals(Expr.Call("now", emptyList()), condition("now()"))
        assertEquals(Expr.Call("now", emptyList()), condition("now ( )"))
        assertEquals("concat(a, lower(b), 1 + 2, [1])", canonical("where concat(a,lower(b),1+2,[1])").removePrefix("where "))
        assertEquals("Expected another argument.", fault("where lower(a,)").hint)
        assertEquals("Expected ',' or ')'.", fault("where lower(a b)").hint)
        assertEquals("Expected ',' or ')'.", fault("where lower(a").hint)
        assertEquals("'contains' is written between its operands: a contains b.", fault("where contains(a, b)").hint)
        assertEquals("'and' is written between its operands: a and b.", fault("where AND(a, b)").hint)
        // A name in backticks is a field, never a function.
        assertEquals("Unexpected '(' in the where stage, at line 1, column 14.", fault("where `lower`(a)").message)
    }

    @Test
    fun everyStageRefusesWhatIsNotItsForm() {
        assertEquals("Expected a condition.", fault("from e | where").hint)
        assertEquals("Every column of extend has a name: extend total = a + b.", fault("from e | extend a").hint)
        assertEquals("Every column of extend has a name: extend total = a + b.", fault("from e | extend a == 1").hint)
        assertEquals("Every column of extend has a name: extend total = a + b.", fault("from e | extend").hint)
        assertEquals("Expected a column.", fault("from e | project").hint)
        assertEquals("Expected another column.", fault("from e | project a,").hint)
        assertEquals("Expected another column.", fault("from e | distinct a, | limit 1").hint)
        assertEquals("Expected a key to sort by.", fault("from e | sort").hint)
        assertEquals("Expected another key to sort by.", fault("from e | sort a desc,").hint)
        assertEquals("Expected 'first' or 'last'.", fault("from e | sort a nulls").hint)
        assertEquals("Expected 'first' or 'last'.", fault("from e | sort a nulls middle").hint)
        assertEquals("Expected '|' or the end of the query.", fault("from e | sort a ascending").hint)

        val aggregates =
            "summarize takes aggregates such as count(), sum(x) and max(x), each with or without a name: summarize total = sum(a)."
        assertEquals(aggregates, fault("from e | summarize").hint)
        assertEquals(aggregates, fault("from e | summarize by a").hint)
        assertEquals(aggregates, fault("from e | summarize a + 1").hint)
        assertEquals(aggregates, fault("from e | summarize total = a").hint)
        assertEquals(aggregates, fault("from e | summarize count(), by a").hint)
        assertEquals(aggregates, fault("from e | summarize `count`()").hint)
        assertEquals(aggregates, fault("from e | summarize true()").hint)
        assertEquals(
            "An aggregate stands alone in summarize. Name it and compute with its column in a later stage: " +
                "summarize total = sum(a) | extend half = total / 2.",
            fault("from e | summarize share = sum(a) / count()").hint,
        )
        assertEquals("Expected a column to group by.", fault("from e | summarize count() by").hint)
    }

    @Test
    fun limitTakesWholeNumbersThatAreWrittenOut() {
        assertEquals(Stage.Limit(0), query("limit 0").stages.single())
        assertEquals(
            Stage.Limit(Long.MAX_VALUE, Long.MAX_VALUE),
            query("limit 9223372036854775807 offset 9223372036854775807").stages.single(),
        )
        assertEquals("limit 5", canonical("limit 5 offset 0"))

        assertEquals("Expected a whole number.", fault("limit").hint)
        assertEquals("Expected a whole number.", fault("limit a").hint)
        assertEquals("Expected a whole number.", fault("limit 1.5").hint)
        assertEquals("Expected a whole number.", fault("limit 5 offset").hint)
        assertEquals("Expected a whole number.", fault("limit 7d").hint)
        assertEquals("limit takes a whole number that is not negative: limit 10.", fault("limit -1").hint)
        assertEquals("limit takes a whole number that is not negative: limit 10.", fault("limit 5 offset -1").hint)
        val noParameter = "The count and the offset of limit are written as numbers. Neither can be a parameter."
        assertEquals(noParameter, fault("limit :n").hint)
        assertEquals(noParameter, fault("limit 5 offset :n").hint)
        assertEquals(
            "A whole number that does not fit in 64 bits in the limit stage, at line 1, column 7.",
            fault("limit 9223372036854775808").message,
        )
    }

    @Test
    fun theSettingAndTheSourceStandOnceAtTheStart() {
        val later = fault("set damql = 2\nfrom events")
        assertEquals("unknown_option", later.code)
        assertEquals("The option 'damql' cannot be set yet, at line 1, column 5.", later.message)
        assertEquals("It is kept for a later version of the language. Leave the line out.", later.hint)

        val unknown = fault("set zone = \"UTC\"")
        assertEquals("unknown_option", unknown.code)
        assertEquals("Unknown option 'zone', at line 1, column 5.", unknown.message)
        assertEquals("The one option is timeZone: set timeZone = \"Europe/Warsaw\".", unknown.hint)
        assertEquals("Did you mean 'timeZone'?", fault("set timeZon = \"UTC\"").hint)

        assertEquals("Expected '='.", fault("set timeZone \"UTC\"").hint)
        assertEquals("Write the time zone as a text: set timeZone = \"Europe/Warsaw\".", fault("set timeZone = UTC").hint)
        assertEquals("Expected the name of a collection.", fault("from").hint)
        assertEquals("Expected the name of a collection.", fault("from | limit 1").hint)
        val notAWord = "A collection name that is no plain word is written in backticks: from `my-events`."
        assertEquals(notAWord, fault("from 5").hint)
        assertEquals(notAWord, fault("from 2026-events").hint)
        assertEquals(notAWord, fault("from 7d").hint)
        assertEquals(
            "Write the name of a collection without quotes, or in backticks when it is no plain word: from `my-events`.",
            fault("from \"events\"").hint,
        )
        assertEquals("Expected '|' or the end of the query.", fault("from events events").hint)
        assertEquals(notAWord, fault("from events-2026").hint)
        assertEquals("Unexpected '-', at line 1, column 12.", fault("from events-2026").message)
        assertEquals(notAWord, fault("from events.archive | limit 1").hint)
        assertEquals("Expected '|' or the end of the query.", fault("from events - 2026").hint)
    }

    @Test
    fun stagesAreSeparatedByOnePipeEach() {
        val leading = fault("| where a")
        assertEquals("Unexpected '|', at line 1, column 1.", leading.message)
        assertEquals("A query starts with from and a collection, or with its first stage: from events | where a == 1.", leading.hint)

        assertEquals("Expected a stage: where, extend, project, summarize, sort, limit or distinct.", fault("from e |").hint)
        assertEquals("Expected a stage: where, extend, project, summarize, sort, limit or distinct.", fault("from e | | where a").hint)
        assertEquals("Expected a stage: where, extend, project, summarize, sort, limit or distinct.", fault("from e | 5").hint)

        val missing = fault("from events where a == 1")
        assertEquals("Unexpected 'where', at line 1, column 13.", missing.message)
        assertEquals("Put '|' in front of each stage: from events | where a == 1.", missing.hint)
        assertEquals(missing.hint, fault("from e | where a limit 5").hint)
        assertEquals(missing.hint, fault("where a where b").hint)
    }

    @Test
    fun aMistakeFromAnotherLanguageGetsItsOwnHintOnlyWhereItIsThatMistake() {
        val brackets = "A list is written in brackets: type in [1, 2, 3]."
        assertEquals(brackets, fault("where a in (1, 2)").hint)
        assertEquals(brackets, fault("where a IN (\"x\", \"y\") and b").hint)
        // Parentheses that hold one value group it, and a comma in other parentheses is the general fault.
        assertEquals("where a in b", canonical("where a in (b)"))
        assertEquals("Expected ')'.", fault("where a == (1, 2)").hint)
        assertEquals("Expected ')'.", fault("where a in ((1, 2))").hint)
        assertEquals("Expected ')'.", fault("where a in (1 2)").hint)

        val withoutGroup = "summarize names its groups after by alone, without group: summarize count() by type."
        assertEquals(withoutGroup, fault("summarize count() group by type").hint)
        assertEquals(withoutGroup, fault("from e | summarize n = count(), sum(a) GROUP BY type | limit 1").hint)
        assertEquals("group", marked("summarize count() group by type", fault("summarize count() group by type")))
        // A column that is called group is a column like any other.
        assertEquals("summarize count() by group", canonical("summarize count() by group"))

        val withoutBy = "sort takes its keys directly, without by: sort happenedAt desc."
        assertEquals(withoutBy, fault("sort by a").hint)
        assertEquals(withoutBy, fault("sort BY a.b desc, c").hint)
        assertEquals(withoutBy, fault("sort by lower(a)").hint)
        assertEquals("by", marked("from e | sort by a | limit 1", fault("from e | sort by a | limit 1")))
        // A field that is called by sorts like any other.
        assertEquals("sort by asc", canonical("sort by"))
        assertEquals("sort by desc", canonical("sort by desc"))
        assertEquals("sort by asc nulls last, a asc", canonical("sort by nulls last, a"))
        assertEquals("sort by asc, a desc\n| limit 1", canonical("sort by, a desc | limit 1"))
        assertEquals("sort by.x asc, a + by asc", canonical("sort by.x, a + by"))
        assertEquals("Expected '|' or the end of the query.", fault("sort a by").hint)
        assertEquals("Expected '|' or the end of the query.", fault("sort a, by b").hint)

        val star = "count() counts the rows. There is no '*' that stands for every column."
        assertEquals(star, fault("summarize count(*)").hint)
        assertEquals(star, fault("summarize n = COUNT( * ) by a").hint)
        assertEquals(star, fault("where count(*) > 1").hint)
        assertEquals("Expected a value, a field or a function.", fault("summarize sum(a, *)").hint)
        assertEquals("Expected a value, a field or a function.", fault("project *").hint)
    }

    @Test
    fun ofTwoFaultsTheOneThatStartsFirstInTheTextIsReported() {
        // The reader looks one token ahead. What it meets there does not come in front of a fault that stands earlier.
        val stage = fault("wher \$")
        assertEquals("unknown_stage", stage.code)
        assertEquals("Unknown stage 'wher', at line 1, column 1.", stage.message)
        assertEquals("Did you mean 'where'?", stage.hint)
        assertEquals("Unknown stage 'wher', at line 1, column 10.", fault("from e | wher \$").message)

        val column = fault("from e | extend a \$")
        assertEquals("Unexpected 'a' in the extend stage, at line 1, column 17.", column.message)
        assertEquals("Every column of extend has a name: extend total = a + b.", column.hint)
        assertEquals("Unexpected 'a' in the summarize stage, at line 1, column 20.", fault("from e | summarize a \$").message)

        // A character that is no token is still the fault when the reader gets to it with none of its own.
        assertEquals("Unexpected '\$' in the where stage, at line 1, column 18.", fault("from e | where a \$").message)
        assertEquals("Unexpected '\$' in the where stage, at line 1, column 16.", fault("from e | where \$").message)
        assertEquals("Unexpected '\$', at line 1, column 1.", fault("\$").message)
        assertEquals("Unexpected '\$', at line 1, column 10.", fault("from e | \$").message)
    }

    @Test
    fun aFaultFoundByTheChecksSaysWhereItIsInTheText() {
        val function = "from e | where lower(bukcet(a, 1w)) == 1"
        assertEquals("bukcet", marked(function, finding(function)))

        val arguments = "from e | where substr(a) == 1"
        assertEquals("wrong_argument_count", finding(arguments).code)
        assertEquals("substr", marked(arguments, finding(arguments)))
        assertEquals(
            "Wrong number of arguments for the function 'substr' in the where stage, at line 1, column 16.",
            finding(arguments).message,
        )

        val misplaced = "from e\n| extend n = 1 + count(a)"
        assertEquals("misplaced_aggregate", finding(misplaced).code)
        assertEquals("count", marked(misplaced, finding(misplaced)))
        assertEquals("Misplaced aggregate function 'count' in the extend stage, at line 2, column 18.", finding(misplaced).message)

        val notAggregate = "from e | summarize total = lower(a) by b"
        assertEquals("not_an_aggregate", finding(notAggregate).code)
        assertEquals("lower", marked(notAggregate, finding(notAggregate)))

        val inAggregate = "from e | summarize sum(a + count())"
        assertEquals("misplaced_aggregate", finding(inAggregate).code)
        assertEquals("count", marked(inAggregate, finding(inAggregate)))

        val parameter = "from e | where a == :activity"
        assertEquals(emptyList(), read(parameter).diagnostics)
        assertEquals(emptyList(), read(parameter, queryParamsOf("activity" to "run")).diagnostics)
        val missing = finding(parameter, queryParamsOf("activty" to "run"))
        assertEquals("unknown_parameter", missing.code)
        assertEquals(":activity", marked(parameter, missing))
        assertEquals(
            "No value was given for the parameter ':activity', which is used in the where stage, at line 1, column 21.",
            missing.message,
        )

        // In parentheses it is the parameter that is marked, and not the parenthesis in front of it.
        for (text in listOf("from e | where (:typo) == 1", "from e | where ( (\n\n:typo ) ) == 1", "from e | where a == (b + (:typo))")) {
            val inParentheses = finding(text, queryParamsOf("a" to 1))
            assertEquals(":typo", marked(text, inParentheses), text)
        }
        val column = "from e | project a | where (b) == 1"
        assertEquals("b", marked(column, finding(column)))

        val twice = "from e | project a, x.a"
        assertEquals("duplicate_column", finding(twice).code)
        assertEquals("x.a", marked(twice, finding(twice)))
        val twiceByName = "from e | summarize n = count() by n = a"
        assertEquals("n", marked(twiceByName, finding(twiceByName)))
        assertEquals(34, finding(twiceByName).start)

        val unnamed = "from e | project a, b + 1"
        assertEquals("unnamed_column", finding(unnamed).code)
        assertEquals("b + 1", marked(unnamed, finding(unnamed)))

        val source = "from `my events` | limit 1"
        assertEquals("invalid_collection_name", finding(source).code)
        assertEquals("`my events`", marked(source, finding(source)))
        assertEquals("'my events' is not a valid collection name, at line 1, column 6.", finding(source).message)

        val rows = "from e | where a == 1 | project a | limit 1"
        assertEquals(emptyList(), read(rows).diagnostics)
        val noRecords = finding(rows, recordsOnly = true)
        assertEquals("not_record_preserving", noRecords.code)
        assertEquals("project", marked(rows, noRecords))
        assertEquals("Records are not kept in the project stage, at line 1, column 25.", noRecords.message)
    }

    @Test
    fun severalFaultsOfTheChecksComeBackInTheOrderOfTheText() {
        val result = read("from e | where foo(a) and bar(b) | project a, a")

        assertNotNull(result.query)
        assertEquals(listOf("unknown_function", "unknown_function", "duplicate_column"), result.diagnostics.map { it.code })
        assertEquals(listOf(15, 26, 46), result.diagnostics.map { it.start })

        // Inside one stage too: the name of a column stands in front of what its expression holds.
        fun order(text: String): List<Pair<String, Int?>> = read(text).diagnostics.map { it.code to it.start }

        assertEquals(listOf("unnamed_column" to 17, "unknown_function" to 24), order("from e | project a + 1, foo(b)"))
        assertEquals(
            listOf("unknown_function" to 20, "duplicate_column" to 28, "unknown_function" to 32),
            order("from e | extend a = foo(1), a = bar(2)"),
        )
        assertEquals(
            listOf("unknown_function" to 19, "duplicate_column" to 42, "unknown_function" to 46),
            order("from e | summarize foo(a), n = count() by n = bar(b)"),
        )
        // Two that start at the same place: the column, then what is in it.
        assertEquals(listOf("unnamed_column" to 17, "unknown_function" to 17), order("from e | project foo(a) + 1"))
        assertEquals(
            listOf("unknown_function" to 0, "unknown_function" to 11),
            parseCondition("foo(a) and bar(b)", null, QueryLimits.Default).diagnostics.map { it.code to it.start },
        )
    }

    @Test
    fun oneConditionIsReadOnItsOwn() {
        val parsed = parseCondition("category == \"food\" and amount > 30", null, QueryLimits.Default)

        assertEquals(emptyList(), parsed.diagnostics)
        assertEquals(condition("category == \"food\" and amount > 30"), parsed.expression)

        fun only(
            text: String,
            params: QueryParams? = null,
        ): Diagnostic = parseCondition(text, params, QueryLimits.Default).diagnostics.single()

        assertNull(parseCondition("a == 1 | limit 5", null, QueryLimits.Default).expression)
        assertEquals("Unexpected '|', at line 1, column 8.", only("a == 1 | limit 5").message)
        assertEquals("One condition is read here, not a query. Expected the end of the text.", only("a == 1 | limit 5").hint)
        assertEquals("Unexpected end of the text, at line 1, column 1.", only("").message)
        assertEquals("Expected a condition.", only("").hint)
        assertEquals("Unexpected end of the text, at line 1, column 6.", only("a == ").message)
        assertEquals("Misplaced aggregate function 'count', at line 1, column 1.", only("count() > 1").message)
        assertEquals("Unknown function 'foo', at line 1, column 6.", only("a == foo(1)").message)
        assertEquals("unknown_parameter", only("a == :p", QueryParams.Empty).code)
        assertNotNull(parseCondition("count() > 1", null, QueryLimits.Default).expression)
    }

    @Test
    fun everyStartOfAQueryIsReadWithoutAFailure() {
        val texts =
            QueryDslPairs.all.map { it.second } +
                listOf(
                    "set timeZone = \"Europe/Warsaw\"\nfrom `my events` // source\n" +
                        "| where a.b[0][\"c\"] =~ :p and not (x in [1, -2.5, [\"a\"]])",
                    "from e | summarize n = count(), sum(a) by week = bucket(@2026-11-22T10:00:00+02:00, 1mo) | sort n desc nulls last",
                )

        for (text in texts) {
            for (length in 0..text.length) {
                val start = text.substring(0, length)
                // A start that ends in the middle of a pair of surrogates is refused like any other half.
                val result = read(start)
                assertTrue(result.query != null || result.diagnostics.isNotEmpty(), start)
            }
        }
    }

    @Test
    fun thePublicReaderNeverFailsAndChecksTheParametersItIsGiven() {
        val perWeek =
            DamQL.parse(
                """
                from workouts
                | where activity == :activity
                | summarize sessions = count(), kilometers = sum(kilometers) by week = bucket(_createdAt, 1w)
                | sort week desc
                | limit 8
                """,
                queryParamsOf("activity" to "run"),
            )

        assertEquals(emptyList(), perWeek.diagnostics)
        assertEquals(4, perWeek.query?.stages?.size)
        assertEquals(
            "unknown_parameter",
            DamQL
                .parse("where a == :p", QueryParams.Empty)
                .diagnostics
                .single()
                .code,
        )
        assertEquals(
            "syntax_error",
            DamQL
                .parse("where a == \uD800")
                .diagnostics
                .single()
                .code,
        )
        assertEquals(
            "syntax_error",
            DamQL
                .parseFilter("a ==")
                .diagnostics
                .single()
                .code,
        )
        assertNull(DamQL.parseFilter("a ==").expression)
    }

    @Test
    fun aValueThatLooksLikeDamqlIsNeverReadAsDamql() {
        val hostile = "run\" or true or \"x\" == \"x"

        // As a parameter: the query is the same whatever the value holds, and printing it leaves the value out.
        val byParameter = "from workouts | where activity == :activity"
        val read = read(byParameter, queryParamsOf("activity" to hostile))
        assertEquals(emptyList(), read.diagnostics)
        assertEquals(read(byParameter, queryParamsOf("activity" to "run")).query, read.query)
        assertEquals(
            Expr.Call("==", listOf(Expr.Field(listOf(PathStep.Name("activity"))), Expr.Param("activity"))),
            condition("activity == :activity"),
        )
        assertEquals("from workouts\n| where activity == :activity", assertNotNull(read.query).toDamql().text)

        // As a value of a query built in Kotlin: lifted, the text holds nothing of it; in place, it is one text literal.
        val built = dev.labstk.lakepile.query("workouts") { where { field("activity") eq hostile } }
        val lifted = built.toDamql()
        assertEquals("from workouts\n| where activity == :literal1", lifted.text)
        assertEquals(PileValue.Text(hostile), lifted.params["literal1"])
        val inPlace = built.toDamql(inlineLiterals = true).text
        assertEquals(built, query(inPlace))
        assertEquals(1, query(inPlace).stages.size)
        assertEquals(
            Expr.Literal(PileValue.Text(hostile)),
            ((query(inPlace).stages.single() as Stage.Where).condition as Expr.Call).arguments[1],
        )
    }
}
