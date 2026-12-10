package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Protects the rule that a query model can always be written as text: what could not be written
 * cannot be made, and what was made cannot change afterwards.
 */
class QueryModelTest {
    private fun field(vararg names: String): Expr.Field = Expr.Field(names.map { PathStep.Name(it) })

    private fun literal(value: Any?): Expr.Literal = Expr.Literal(PileValue.of(value))

    @Test
    fun aLiteralIsAScalarOrAListOfScalarsAndLists() {
        literal(null)
        literal(true)
        literal(5)
        literal(8.4)
        literal("run")
        literal(pileListOf(1, "a", pileListOf(true)))

        val failure = assertFailsWith<LakePileException.InvalidQuery> { literal(pileObject { "name" to "river loop" }) }
        assertEquals("An object cannot be written as a literal in a query.", failure.message)
        assertEquals("Pass it as a parameter, and give the value when the query runs.", failure.hint)
        assertFailsWith<LakePileException.InvalidQuery> { literal(pileListOf(1, pileObject { "a" to 1 })) }
    }

    @Test
    fun aTextThatCannotBeWrittenAsUtf8IsRefusedWhereverItStands() {
        val half = "a\uD800"

        assertFailsWith<LakePileException.InvalidQuery> { literal(half) }
        assertFailsWith<LakePileException.InvalidQuery> { literal(pileListOf(half)) }
        assertFailsWith<LakePileException.InvalidQuery> { PathStep.Name(half) }
        assertFailsWith<LakePileException.InvalidQuery> { Named(half, field("a")) }
        assertFailsWith<LakePileException.InvalidQuery> { Aggregate(half, "count", emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Query(half, emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Query("events", emptyList(), timeZone = half) }
    }

    @Test
    fun anOperatorTakesItsNumberOfArgumentsAndNoOther() {
        Expr.Call("==", listOf(field("a"), literal(1)))
        Expr.Call("not", listOf(field("a")))
        Expr.Call("-", listOf(field("a")))
        Expr.Call("-", listOf(field("a"), literal(1)))

        val failure = assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("==", listOf(field("a"))) }
        assertEquals("The operator '==' takes 2 arguments, not 1.", failure.message)
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("not", listOf(field("a"), field("b"))) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("-", emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("and", listOf(field("a"), field("b"), field("c"))) }
    }

    @Test
    fun aFunctionNameIsAnIdentifierThatIsNoWordOfTheLanguage() {
        Expr.Call("count", emptyList())
        Expr.Call("notKnownYet", listOf(field("a")))
        Expr.Call("where", listOf(field("a")))

        assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("my function", emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("", emptyList()) }
        for (word in listOf("true", "FALSE", "Null", "AND", "Contains", "startswith")) {
            val failure = assertFailsWith<LakePileException.InvalidQuery>(word) { Expr.Call(word, listOf(field("a"), field("b"))) }
            assertEquals("'$word' is a word of the language and cannot be the name of a function.", failure.message)
        }
        assertFailsWith<LakePileException.InvalidQuery> { Aggregate(null, "and", listOf(field("a"), field("b"))) }
        assertFailsWith<LakePileException.InvalidQuery> { Aggregate(null, "==", listOf(field("a"), field("b"))) }
    }

    @Test
    fun aFunctionOfTheLanguageHasOneSpelling() {
        val failure = assertFailsWith<LakePileException.InvalidQuery> { Expr.Call("COUNT", emptyList()) }

        assertEquals("The function 'COUNT' is written 'count'.", failure.message)
        assertFailsWith<LakePileException.InvalidQuery> { Aggregate(null, "countdistinct", listOf(field("a"))) }
    }

    @Test
    fun aParameterNameIsAnIdentifier() {
        Expr.Param("activity")
        Expr.Param("_a1")

        val failure = assertFailsWith<LakePileException.InvalidQuery> { Expr.Param("my activity") }
        assertEquals("'my activity' cannot be the name of a parameter.", failure.message)
        assertEquals("A name here starts with a letter or '_', and has letters, digits and '_' only.", failure.hint)
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Param("") }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Param("1a") }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Param("żółć") }
    }

    @Test
    fun aFieldPathStartsWithANameAndAnIndexIsNotNegative() {
        Expr.Field(listOf(PathStep.Name("tags"), PathStep.Index(0), PathStep.Name("")))

        assertFailsWith<LakePileException.InvalidQuery> { Expr.Field(emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.Field(listOf(PathStep.Index(0))) }
        assertFailsWith<LakePileException.InvalidQuery> { PathStep.Index(-1) }
    }

    @Test
    fun aDurationIsNotNegativeAndALocalTimeIsOneThatExists() {
        Expr.Duration(0, Expr.Duration.Unit.Days)
        Expr.LocalTime(2024, 2, 29)
        Expr.LocalTime(0, 1, 1)
        Expr.LocalTime(9999, 12, 31, 23, 59, 59, 999)

        assertFailsWith<LakePileException.InvalidQuery> { Expr.Duration(-1, Expr.Duration.Unit.Days) }
        val failure = assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 2, 30) }
        assertEquals("There is no such date and time of day.", failure.message)
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 2, 29) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 13, 1) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 0, 1) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 0) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(10000, 1, 1) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(-1, 1, 1) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 1, hour = 24) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 1, minute = 60) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 1, second = 60) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 1, millisecond = 1000) }
        assertFailsWith<LakePileException.InvalidQuery> { Expr.LocalTime(2026, 1, 1, hour = -1) }
    }

    @Test
    fun aLimitCountsFromZero() {
        Stage.Limit(0)
        Stage.Limit(Long.MAX_VALUE, Long.MAX_VALUE)

        assertFailsWith<LakePileException.InvalidQuery> { Stage.Limit(-1) }
        assertFailsWith<LakePileException.InvalidQuery> { Stage.Limit(1, offset = -1) }
    }

    @Test
    fun aStageHoldsSomething() {
        val failure = assertFailsWith<LakePileException.InvalidQuery> { Stage.Extend(emptyList()) }
        assertEquals("An extend stage needs at least one column.", failure.message)
        assertFailsWith<LakePileException.InvalidQuery> { Stage.Project(emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Stage.Distinct(emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Stage.Sort(emptyList()) }
        assertFailsWith<LakePileException.InvalidQuery> { Stage.Summarize(emptyList(), listOf(Named(null, field("a")))) }
    }

    @Test
    fun everyColumnOfAnExtendStageHasAName() {
        Stage.Extend(listOf(Named("pace", field("a"))))

        val failure = assertFailsWith<LakePileException.InvalidQuery> { Stage.Extend(listOf(Named(null, field("a")))) }
        assertEquals("Every column of an extend stage needs a name.", failure.message)
    }

    @Test
    fun anExpressionIsNestedAtMost128LevelsDeep() {
        var expression: Expr = field("a")
        repeat(127) { expression = Expr.Call("not", listOf(expression)) }
        val deepest = expression

        val failure = assertFailsWith<LakePileException.LimitExceeded> { Expr.Call("not", listOf(deepest)) }
        assertEquals("An expression is nested more than 128 levels deep.", failure.message)
        assertEquals(
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "No query nests deeper than 128 levels.",
            failure.hint,
        )
    }

    @Test
    fun anAggregateIsOneLevelAboveItsDeepestArgument() {
        var expression: Expr = field("a")
        repeat(126) { expression = Expr.Call("not", listOf(expression)) }
        val deepestArgument = expression
        // 128 levels deep: an expression that can be made, and one level too many under an aggregate.
        val oneLevelMore = Expr.Call("not", listOf(deepestArgument))

        Aggregate("deepest", "max", listOf(field("a"), deepestArgument))

        // With it, the reader and the checks would count 129 levels, and the model could not be read back.
        val failure = assertFailsWith<LakePileException.LimitExceeded> { Aggregate("deepest", "max", listOf(field("a"), oneLevelMore)) }
        assertEquals("limit_exceeded", failure.code)
        assertEquals("An expression is nested more than 128 levels deep.", failure.message)
        assertEquals(
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "No query nests deeper than 128 levels.",
            failure.hint,
        )
    }

    @Test
    fun aListLiteralCountsItsOwnNestingAsDepth() {
        var list = pileListOf(1)
        repeat(126) { list = pileListOf(list) }
        val deepestList = list
        Expr.Literal(deepestList) // a list nested 127 deep is an expression of depth 128

        assertFailsWith<LakePileException.LimitExceeded> { Expr.Literal(pileListOf(deepestList)) }
    }

    @Test
    fun aModelDoesNotChangeWhenTheListItWasMadeFromDoes() {
        val arguments = mutableListOf<Expr>(field("a"), literal(1))
        val call = Expr.Call("==", arguments)
        val steps = mutableListOf<PathStep>(PathStep.Name("a"))
        val path = Expr.Field(steps)
        val stages = mutableListOf<Stage>(Stage.Limit(1))
        val query = Query("events", stages)

        arguments.clear()
        steps.add(PathStep.Index(0))
        stages.clear()

        assertEquals(2, call.arguments.size)
        assertEquals(1, path.path.size)
        assertEquals(1, query.stages.size)
    }

    @Test
    fun theListsOfAModelCannotBeChangedThroughACast() {
        // Made from lists that can be changed: a plain copy of one could be changed through a cast as well.
        val call = Expr.Call("==", mutableListOf(field("a"), literal(1)))
        val sort = Stage.Sort(mutableListOf(SortKey(field("a")), SortKey(field("b"))))
        val query = Query("events", mutableListOf(Stage.Limit(1), Stage.Limit(2)))

        assertFails { (call.arguments as MutableList<*>).clear() }
        assertFails { (sort.keys as MutableList<*>).clear() }
        assertFails { (query.stages as MutableList<*>).clear() }
        assertEquals(2, call.arguments.size)
        assertEquals(2, sort.keys.size)
        assertEquals(2, query.stages.size)
    }

    @Test
    fun twoModelsAreEqualWhenTheyHoldTheSame() {
        fun build(count: Long): Query =
            Query(
                "workouts",
                listOf(
                    Stage.Where(Expr.Call("==", listOf(field("activity"), literal("run")))),
                    Stage.Extend(listOf(Named("pace", Expr.Call("/", listOf(field("minutes"), field("kilometers")))))),
                    Stage.Summarize(listOf(Aggregate("runs", "count", emptyList())), listOf(Named(null, field("week")))),
                    Stage.Project(listOf(Named(null, field("runs")))),
                    Stage.Distinct(listOf(Named(null, field("runs")))),
                    Stage.Sort(listOf(SortKey(field("runs"), SortDirection.Descending, NullsPosition.Last))),
                    Stage.Limit(count),
                ),
                timeZone = "Europe/Warsaw",
            )

        assertEquals(build(12), build(12))
        assertEquals(build(12).hashCode(), build(12).hashCode())
        assertNotEquals(build(12), build(13))
        assertNotEquals(Query("a", emptyList()), Query("b", emptyList()))
        assertNotEquals(Query("a", emptyList()), Query(null, emptyList()))
        assertNotEquals(Query("a", emptyList()), Query("a", emptyList(), timeZone = "UTC"))
        assertNotEquals<Expr>(field("a"), field("a", "b"))
        assertNotEquals<Expr>(Expr.Call("+", listOf(field("a"), literal(1))), Expr.Call("-", listOf(field("a"), literal(1))))
        assertNotEquals(Aggregate("a", "sum", listOf(field("x"))), Aggregate("b", "sum", listOf(field("x"))))
    }

    @Test
    fun aQueryOfWhereSortAndLimitGivesBackRecords() {
        val condition = Expr.Call("==", listOf(field("a"), literal(1)))

        assertTrue(Query("events", emptyList()).isRecordPreserving)
        assertTrue(
            Query("events", listOf(Stage.Where(condition), Stage.Sort(listOf(SortKey(field("a")))), Stage.Limit(5))).isRecordPreserving,
        )
        assertFalse(Query("events", listOf(Stage.Where(condition), Stage.Project(listOf(Named(null, field("a")))))).isRecordPreserving)
        assertFalse(Query("events", listOf(Stage.Extend(listOf(Named("b", field("a")))))).isRecordPreserving)
        assertFalse(Query("events", listOf(Stage.Distinct(listOf(Named(null, field("a")))))).isRecordPreserving)
        assertFalse(Query("events", listOf(Stage.Summarize(listOf(Aggregate(null, "count", emptyList()))))).isRecordPreserving)
    }

    @Test
    fun theFunctionsOfTheLanguageAreTheOnesOfItsSpecification() {
        val plain =
            listOf(
                "exists",
                "coalesce",
                "if",
                "lower",
                "upper",
                "trim",
                "len",
                "concat",
                "substr",
                "abs",
                "floor",
                "ceil",
                "toInt",
                "toFloat",
                "round",
                "integerDivide",
                "now",
                "time",
                "year",
                "month",
                "day",
                "weekday",
                "hour",
                "bucket",
                "shift",
                "has",
                "typeOf",
            )
        val aggregates = listOf("count", "sum", "avg", "min", "max", "countDistinct", "first", "last", "argMax", "argMin")

        assertEquals(
            plain.sorted(),
            QueryFunctions.all
                .filterNot { it.aggregate }
                .map { it.name }
                .sorted(),
        )
        assertEquals(
            aggregates.sorted(),
            QueryFunctions.all
                .filter { it.aggregate }
                .map { it.name }
                .sorted(),
        )
    }
}
