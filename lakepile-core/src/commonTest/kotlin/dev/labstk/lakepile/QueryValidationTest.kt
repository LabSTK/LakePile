package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Protects the checks that are made before a query runs: each fault is found, and its message
 * names the stage and says what to do.
 */
class QueryValidationTest {
    private fun field(vararg names: String): Expr.Field = Expr.Field(names.map { PathStep.Name(it) })

    private fun literal(value: Any?): Expr.Literal = Expr.Literal(PileValue.of(value))

    private fun call(
        name: String,
        vararg arguments: Expr,
    ): Expr.Call = Expr.Call(name, arguments.toList())

    private fun column(
        expr: Expr,
        name: String? = null,
    ): Named = Named(name, expr)

    private fun query(vararg stages: Stage): Query = Query("workouts", stages.toList())

    private fun onlyFault(
        query: Query,
        params: QueryParams? = null,
        limits: QueryLimits = QueryLimits.Default,
        recordsOnly: Boolean = false,
    ): Diagnostic {
        val faults = query.validate(params, limits, recordsOnly)
        assertEquals(1, faults.size, "expected one diagnostic, got $faults")
        return faults.single()
    }

    @Test
    fun aQueryThatMakesSenseHasNoDiagnostics() {
        val perWeek =
            query(
                Stage.Where(call("==", field("activity"), Expr.Param("activity"))),
                Stage.Extend(listOf(column(call("/", field("minutes"), field("kilometers")), "pace"))),
                Stage.Summarize(
                    listOf(Aggregate("sessions", "count", emptyList()), Aggregate(null, "sum", listOf(field("kilometers")))),
                    listOf(column(call("bucket", field("_createdAt"), Expr.Duration(1, Expr.Duration.Unit.Weeks)), "week")),
                ),
                Stage.Sort(listOf(SortKey(field("week"), SortDirection.Descending))),
                Stage.Limit(8),
            )

        assertEquals(emptyList(), perWeek.validate())
        assertEquals(emptyList(), perWeek.validate(queryParamsOf("activity" to "run")))
        assertEquals(emptyList(), Query(null, emptyList()).validate())
    }

    @Test
    fun anUnknownFunctionIsNamedWithTheNearestOneThatExists() {
        val fault = onlyFault(query(Stage.Where(call("==", call("bukcet", field("_createdAt")), literal(1)))))

        assertEquals("unknown_function", fault.code)
        assertEquals("Unknown function 'bukcet' in the where stage (stage 1).", fault.message)
        assertEquals("Did you mean 'bucket'?", fault.hint)
        assertEquals(Diagnostic.Severity.Error, fault.severity)
        assertNull(fault.start)
        assertNull(fault.end)

        // A name is compared with others only up to 64 characters, so that the work of a hint does not grow with it.
        val longName = "c".repeat(30) + "ountDistinct" + "t".repeat(30)
        assertNull(onlyFault(query(Stage.Where(call(longName, field("a"))))).hint)
        assertEquals("a".repeat(64), nearest("a".repeat(63) + "b", listOf("a".repeat(64))))
        assertNull(nearest("a".repeat(64) + "b", listOf("a".repeat(64))))

        val farFromAll = onlyFault(query(Stage.Where(call("frobnicate", field("a")))))
        assertEquals("Unknown function 'frobnicate' in the where stage (stage 1).", farFromAll.message)
        assertNull(farFromAll.hint)
    }

    @Test
    fun aColumnThatTheStageBeforeCannotHaveIsRefusedWithTheNearestOneThatItHas() {
        val misspelled =
            query("workouts") {
                summarize {
                    "sessions" to count()
                    by("week" to bucket(createdAt, 1.weeks))
                }
                sortByDesc("wek")
            }
        val fault = onlyFault(misspelled)
        assertEquals("unknown_column", fault.code)
        assertEquals("Unknown column 'wek' in the sort stage (stage 2).", fault.message)
        assertEquals("Did you mean 'week'?", fault.hint)

        fun codes(block: QueryBuilder.() -> Unit): List<String> = query("t", block).validate().map { it.code }

        // Each stage that names its columns: what it gives is there, and nothing else is, the names of a record included.
        for (naming in listOf<QueryBuilder.() -> Unit>(
            {
                project {
                    column(field("a"))
                    "b" to field("x")
                }
            },
            {
                distinct {
                    column(field("a"))
                    "b" to field("x")
                }
            },
            {
                summarize {
                    "b" to count()
                    by(field("a"))
                }
            },
        )) {
            assertEquals(
                emptyList(),
                codes {
                    naming()
                    where { (field("a") eq 1) and (field("b") eq 2) }
                    sortBy("b")
                },
            )
            for (gone in listOf("x", "_id", "_createdAt", "_data", "A")) {
                assertEquals(
                    listOf("unknown_column"),
                    codes {
                        naming()
                        where { field(gone) eq 1 }
                    },
                    gone,
                )
                assertEquals(
                    listOf("unknown_column"),
                    codes {
                        naming()
                        project(field(gone))
                    },
                    gone,
                )
                assertEquals(
                    listOf("unknown_column"),
                    codes {
                        naming()
                        summarize { "n" to max(field(gone)) }
                    },
                    gone,
                )
                assertEquals(
                    listOf("unknown_column"),
                    codes {
                        naming()
                        summarize {
                            "n" to count()
                            by(field(gone))
                        }
                    },
                    gone,
                )
            }
        }
        // An extend adds its columns one after the other, and each is there for the ones behind it and for the stages after it.
        assertEquals(
            emptyList(),
            codes {
                project(field("a"))
                extend {
                    "b" to field("a") + 1
                    "c" to field("b") + 1
                }
                sortBy("c")
            },
        )
        assertEquals(
            listOf("unknown_column"),
            codes {
                project(field("a"))
                extend {
                    "b" to field("c") + 1
                    "c" to field("a") + 1
                }
            },
        )
        // Below a column nothing is certain, and a row that is still a record can have any field.
        assertEquals(
            emptyList(),
            codes {
                project { "d" to field("_data") }
                sortBy(field("d", "nobody", "knows"))
            },
        )
        assertEquals(
            emptyList(),
            codes {
                extend { "b" to field("a") }
                where { field("anything") eq 1 }
                sortBy("goes")
            },
        )
    }

    @Test
    fun theHintOfAnUnknownColumnIsShortWhateverTheNumberOfColumns() {
        val many = Stage.Project(List(200) { Named("column$it", field("a")) })
        val fault = onlyFault(query(many, Stage.Sort(listOf(SortKey(field("zzz"))))))

        assertEquals(
            "The stage before it gives these columns: " + List(10) { "column$it" }.joinToString() + " and 190 more.",
            fault.hint,
        )
    }

    @Test
    fun aTextWhereAnAggregateOrExistsTakesAFieldIsRefused() {
        val fault = onlyFault(query("t") { summarize { "n" to sum("minutes") } })
        assertEquals("text_for_a_field", fault.code)
        assertEquals("The argument of 'sum' is a text and not a field in the summarize stage (stage 1).", fault.message)
        assertEquals("Write the field as field(…): sum(field(\"minutes\")).", fault.hint)

        val exists = onlyFault(query("t") { where { (field("a") eq 1) and exists("email") } })
        assertEquals("text_for_a_field", exists.code)
        assertEquals("Write the field as field(…): exists(field(\"minutes\")).", exists.hint)

        for (name in listOf("count", "sum", "avg", "min", "max", "countDistinct", "first", "last")) {
            assertEquals("text_for_a_field", onlyFault(query("t") { summarize { "n" to aggregate(name, "a") } }).code, name)
        }
        assertEquals("text_for_a_field", onlyFault(query("t") { summarize { "n" to argMax("a", field("b")) } }).code)
        assertEquals("text_for_a_field", onlyFault(query("t") { summarize { "n" to argMin(field("a"), "b") } }).code)
        // A text that is worked out, a number and a parameter are no slip of this kind, and other functions take texts.
        assertEquals(
            emptyList(),
            query("t") {
                where { exists(param("p")) and (lower("A") eq field("a")) }
                summarize {
                    "n" to sum(1)
                    "m" to max(lower(field("a")))
                }
            }.validate(),
        )
    }

    @Test
    fun aFunctionSaysHowManyArgumentsItTakes() {
        fun hint(expr: Expr): String? {
            val fault = onlyFault(query(Stage.Where(expr)))
            assertEquals("wrong_argument_count", fault.code)
            return fault.hint
        }

        val fault = onlyFault(query(Stage.Where(call("lower"))))
        assertEquals("Wrong number of arguments for the function 'lower' in the where stage (stage 1).", fault.message)
        assertEquals("'lower' takes 1 argument, not 0.", fault.hint)
        assertEquals("'substr' takes 2 or 3 arguments, not 1.", hint(call("substr", field("a"))))
        assertEquals("'concat' takes 2 or more arguments, not 1.", hint(call("concat", field("a"))))
        assertEquals("'now' takes no argument, not 1.", hint(call("now", field("a"))))

        val aggregate = onlyFault(query(Stage.Summarize(listOf(Aggregate(null, "count", listOf(field("a"), field("b")))))))
        assertEquals("wrong_argument_count", aggregate.code)
        assertEquals("Wrong number of arguments for the function 'count' in the summarize stage (stage 1).", aggregate.message)
        assertEquals("'count' takes 0 or 1 arguments, not 2.", aggregate.hint)
    }

    @Test
    fun anAggregateStandsOnlyAsAnAggregateOfSummarize() {
        val count = call("count")
        val misplaced =
            listOf(
                Stage.Where(call(">", count, literal(1))) to "where",
                Stage.Extend(listOf(column(count, "total"))) to "extend",
                Stage.Project(listOf(column(count))) to "project",
                Stage.Distinct(listOf(column(count))) to "distinct",
                Stage.Sort(listOf(SortKey(count))) to "sort",
                Stage.Summarize(listOf(Aggregate(null, "sum", listOf(field("a")))), listOf(column(count))) to "summarize",
                Stage.Summarize(listOf(Aggregate(null, "sum", listOf(count)))) to "summarize",
            )

        for ((stage, name) in misplaced) {
            val fault = onlyFault(query(stage))
            assertEquals("misplaced_aggregate", fault.code, name)
            assertEquals("Misplaced aggregate function 'count' in the $name stage (stage 1).", fault.message)
            assertEquals(
                "An aggregate is written directly after summarize: summarize total = count(). Use its column in the stages that follow.",
                fault.hint,
            )
        }
    }

    @Test
    fun summarizeTakesAggregateFunctionsOnly() {
        val fault = onlyFault(query(Stage.Summarize(listOf(Aggregate(null, "lower", listOf(field("a")))))))

        assertEquals("not_an_aggregate", fault.code)
        assertEquals("The function 'lower' is not an aggregate but is used as one in the summarize stage (stage 1).", fault.message)
        assertEquals(
            "summarize takes aggregates such as count(), sum(x) and max(x). Compute other values in an extend stage.",
            fault.hint,
        )
    }

    @Test
    fun aParameterThatWasNotGivenIsReportedOnlyWhenTheParametersAreKnown() {
        val byActivity = query(Stage.Where(call("==", field("activity"), Expr.Param("activity"))))

        assertEquals(emptyList(), byActivity.validate())
        assertEquals(emptyList(), byActivity.validate(queryParamsOf("activity" to "run", "more" to 1)))

        val misspelled = onlyFault(byActivity, queryParamsOf("activty" to "run"))
        assertEquals("unknown_parameter", misspelled.code)
        assertEquals("No value was given for the parameter ':activity', which is used in the where stage (stage 1).", misspelled.message)
        assertEquals("Did you mean ':activty'?", misspelled.hint)

        val none = onlyFault(byActivity, QueryParams.Empty)
        assertEquals("Give every parameter of the query a value when it runs.", none.hint)
    }

    @Test
    fun aColumnWithoutANameIsNamedAfterItsExpression() {
        val week = Expr.Duration(1, Expr.Duration.Unit.Weeks)

        assertEquals("activity", derivedName(field("activity")))
        assertEquals("name", derivedName(field("route", "name")))
        assertEquals("tags_0", derivedName(Expr.Field(listOf(PathStep.Name("tags"), PathStep.Index(0)))))
        assertEquals("m_1_2", derivedName(Expr.Field(listOf(PathStep.Name("a"), PathStep.Name("m"), PathStep.Index(1), PathStep.Index(2)))))
        assertEquals("now", derivedName(call("now")))
        assertEquals("lower_activity", derivedName(call("lower", field("activity"))))
        assertEquals("bucket_happenedAt", derivedName(call("bucket", field("happenedAt"), week)))
        assertEquals("concat_a_name", derivedName(call("concat", field("a"), literal("-"), field("route", "name"))))
        assertEquals("lower", derivedName(call("lower", call("trim", field("a")))))
        assertNull(derivedName(call("+", field("a"), literal(1))))
        assertNull(derivedName(literal(1)))
        assertNull(derivedName(Expr.Param("p")))
        assertNull(derivedName(week))
        assertEquals("count", derivedName(Aggregate(null, "count", emptyList())))
        assertEquals("sum_durationMinutes", derivedName(Aggregate(null, "sum", listOf(field("durationMinutes")))))
        assertEquals(
            "argMax_distanceKilometers__id",
            derivedName(Aggregate(null, "argMax", listOf(field("distanceKilometers"), field("_id")))),
        )
        assertEquals("total", derivedName(Aggregate("total", "sum", listOf(field("a")))))
    }

    @Test
    fun aColumnThatCannotBeNamedAfterItsExpressionNeedsAName() {
        val sum = call("+", field("a"), literal(1))
        val unnamed =
            listOf(
                Stage.Project(listOf(column(field("a")), column(sum))) to "project",
                Stage.Distinct(listOf(column(sum))) to "distinct",
                Stage.Summarize(listOf(Aggregate(null, "count", emptyList())), listOf(column(sum))) to "summarize",
            )

        for ((stage, name) in unnamed) {
            val fault = onlyFault(query(stage))
            assertEquals("unnamed_column", fault.code, name)
            assertEquals("Unnamed column in the $name stage (stage 1).", fault.message)
            assertEquals("Its name cannot be made from its expression. Write a name in front of it: total = a + b.", fault.hint)
        }
        assertEquals(emptyList(), query(Stage.Project(listOf(column(sum, "next")))).validate())
    }

    @Test
    fun theColumnsOfOneStageHaveDifferentNames() {
        val twice =
            listOf(
                Stage.Project(listOf(column(field("a")), column(field("b", "a")))) to "a",
                Stage.Project(listOf(column(field("a"), "x"), column(field("b"), "x"))) to "x",
                Stage.Extend(listOf(column(field("a"), "x"), column(field("b"), "x"))) to "x",
                Stage.Distinct(listOf(column(field("a")), column(field("b"), "a"))) to "a",
                Stage.Summarize(
                    listOf(
                        Aggregate(null, "sum", listOf(call("+", field("a"), literal(1)))),
                        Aggregate(null, "sum", listOf(call("+", field("b"), literal(1)))),
                    ),
                ) to "sum",
                Stage.Summarize(listOf(Aggregate("week", "count", emptyList())), listOf(column(field("week")))) to "week",
            )

        for ((stage, name) in twice) {
            val fault = onlyFault(query(stage))
            assertEquals("duplicate_column", fault.code, name)
            assertTrue(fault.message.startsWith("Two columns are named '$name' in the "), fault.message)
            assertEquals("Give one of them another name: total = sum(a).", fault.hint)
        }
        // The same name in two stages is no fault: each stage names its own columns.
        assertEquals(
            emptyList(),
            query(Stage.Extend(listOf(column(field("a"), "x"))), Stage.Extend(listOf(column(field("b"), "x")))).validate(),
        )
    }

    @Test
    fun theSourceIsACollectionNameAnApplicationCanUse() {
        for (name in listOf("", "_cache", "bad name", "ends.", "a/b")) {
            val fault = onlyFault(Query(name, emptyList()))
            assertEquals("invalid_collection_name", fault.code, name)
            assertEquals("'$name' is not a valid collection name.", fault.message)
            assertEquals(
                "A name has 1 to 128 characters: letters a-z and A-Z, digits, '_', '.' and '-'. " +
                    "It starts with a letter or a digit and does not end with '.'.",
                fault.hint,
            )
        }
        assertEquals(emptyList(), Query("events-2026.archive", emptyList()).validate())
    }

    @Test
    fun aQueryThatIsToGiveRecordsHasOnlyWhereSortAndLimit() {
        val projected =
            query(Stage.Where(call("==", field("a"), literal(1))), Stage.Project(listOf(column(field("a")))), Stage.Limit(5))

        assertEquals(emptyList(), projected.validate())
        val fault = onlyFault(projected, recordsOnly = true)
        assertEquals("not_record_preserving", fault.code)
        assertEquals("Records are not kept in the project stage (stage 2).", fault.message)
        assertEquals("Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.", fault.hint)
        assertEquals(
            emptyList(),
            query(Stage.Where(call("==", field("a"), literal(1))), Stage.Limit(5)).validate(recordsOnly = true),
        )
    }

    @Test
    fun anExpressionDeeperThanTheLimitIsReportedAndNotWalkedPast() {
        val threeDeep = call("not", call("not", field("a")))
        val fourDeep = call("not", threeDeep)
        val limits = QueryLimits(nestingDepth = 3)

        assertEquals(emptyList(), query(Stage.Where(threeDeep)).validate(limits = limits))
        val fault = onlyFault(query(Stage.Where(fourDeep)), limits = limits)
        assertEquals("query_too_deep", fault.code)
        assertEquals("An expression is nested more than 3 levels deep in the where stage (stage 1).", fault.message)
        assertEquals(
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "The limit is nestingDepth, at most 128.",
            fault.hint,
        )
        // An aggregate is one level above its arguments.
        val aggregate = Aggregate(null, "sum", listOf(threeDeep))
        assertEquals("query_too_deep", onlyFault(query(Stage.Summarize(listOf(aggregate))), limits = limits).code)
    }

    @Test
    fun aQueryWithMoreStagesThanTheLimitIsReported() {
        val limits = QueryLimits(stages = 2)

        assertEquals(emptyList(), query(Stage.Limit(1), Stage.Limit(2)).validate(limits = limits))
        val fault = onlyFault(query(Stage.Limit(1), Stage.Limit(2), Stage.Limit(3)), limits = limits)
        assertEquals("too_many_stages", fault.code)
        assertEquals("The query has more than 2 stages.", fault.message)
        assertEquals("Do the work in fewer stages. The limit is stages, at most 256.", fault.hint)
    }

    @Test
    fun theDiagnosticsOfAQueryComeBackByStageAndInsideAStageByColumn() {
        val faults =
            query(
                Stage.Project(listOf(column(call("+", field("a"), literal(1))), column(call("foo", field("b"))))),
                Stage.Summarize(
                    listOf(Aggregate(null, "bar", listOf(field("foo_b"))), Aggregate("n", "count", emptyList())),
                    listOf(column(call("baz", field("foo_b")), "n")),
                ),
                Stage.Sort(listOf(SortKey(call("first", field("n"))), SortKey(call("qux", field("n"))))),
            ).validate()

        assertEquals(
            listOf(
                "Unnamed column in the project stage (stage 1).",
                "Unknown function 'foo' in the project stage (stage 1).",
                "Unknown function 'bar' in the summarize stage (stage 2).",
                "Two columns are named 'n' in the summarize stage (stage 2).",
                "Unknown function 'baz' in the summarize stage (stage 2).",
                "Misplaced aggregate function 'first' in the sort stage (stage 3).",
                "Unknown function 'qux' in the sort stage (stage 3).",
            ),
            faults.map { it.message },
        )
    }

    @Test
    fun noMoreThanAHundredDiagnosticsComeBack() {
        val manyFaults = Stage.Project(List(250) { column(call("unknown$it", field("a")), "c$it") })

        assertEquals(100, query(manyFaults).validate().size)
    }

    /** Names that count the work done with them: how often one is asked for, and how many are walked. */
    private class CountedNames(
        private val names: List<String>,
    ) : AbstractSet<String>() {
        private val asSet = names.toHashSet()
        var asked = 0
        var walked = 0

        override val size: Int get() = names.size

        override fun contains(element: String): Boolean {
            asked++
            return element in asSet
        }

        override fun iterator(): Iterator<String> {
            val each = names.iterator()
            return object : Iterator<String> {
                override fun hasNext(): Boolean = each.hasNext()

                override fun next(): String {
                    walked++
                    return each.next()
                }
            }
        }
    }

    @Test
    fun theWorkOfTheChecksDoesNotGrowWithTheParametersThatWereGiven() {
        // A thousand uses of parameters that were not given, and a thousand names that were. No clock: the work is counted.
        val given = CountedNames(List(1_000) { "given$it" })
        val uses = List(1_000) { Expr.Param("missing$it") }
        val checker = QueryChecker(given, QueryLimits.Default)

        checker.query(query(Stage.Where(call("concat", *uses.toTypedArray()))), recordsOnly = false)

        assertEquals(100, checker.findings.size)
        assertTrue(checker.findings.all { it.code == "unknown_parameter" })
        // The walk ends with the hundredth diagnostic, and a near name is looked for among the first hundred names.
        assertTrue(given.asked <= 100, "the names were asked for one ${given.asked} times")
        assertTrue(given.walked <= 100 * 100, "${given.walked} names were compared")
    }

    @Test
    fun theWalkOfAQueryEndsWithTheHundredthDiagnostic() {
        val given = CountedNames(listOf("p"))
        val unknown = List(1_000) { call("unknown$it", Expr.Param("p")) }

        val inOneExpression = QueryChecker(given, QueryLimits.Default)
        inOneExpression.query(query(Stage.Where(call("concat", *unknown.toTypedArray()))), recordsOnly = false)
        assertEquals(100, inOneExpression.findings.size)
        // What stands behind the hundredth function that does not exist is not looked at: its parameter is not asked for.
        assertTrue(given.asked <= 100, "the names were asked for one ${given.asked} times")

        given.asked = 0
        val inManyColumns = QueryChecker(given, QueryLimits.Default)
        val columns = Stage.Project(List(500) { column(unknown[it], "c$it") })
        inManyColumns.query(query(columns, columns, Stage.Sort(unknown.map { SortKey(it) })), recordsOnly = false)
        assertEquals(100, inManyColumns.findings.size)
        assertTrue(given.asked <= 100, "the names were asked for one ${given.asked} times")
    }

    @Test
    fun aNearNameForAParameterIsLookedForAmongTheFirstHundredThatWereGiven() {
        val byActivity = query(Stage.Where(call("==", field("activity"), Expr.Param("activity"))))
        val others = List(99) { "other$it" to it }

        val amongTheFirstHundred = queryParamsOf(*others.toTypedArray(), "activty" to "run")
        assertEquals("Did you mean ':activty'?", onlyFault(byActivity, amongTheFirstHundred).hint)

        val behindThem = queryParamsOf(*others.toTypedArray(), "another" to 1, "activty" to "run")
        assertEquals("Give every parameter of the query a value when it runs.", onlyFault(byActivity, behindThem).hint)
    }

    @Test
    fun aMessageShowsANameCutAndWithoutItsLineBreaks() {
        val fault = onlyFault(query(Stage.Where(call("==", field("a"), Expr.Param("a".repeat(60))))), QueryParams.Empty)

        assertEquals(
            "No value was given for the parameter ':${"a".repeat(40)}…', which is used in the where stage (stage 1).",
            fault.message,
        )
        val forged = onlyFault(Query("x\ninfo: all is well", emptyList()))
        assertEquals("'x?info: all is well' is not a valid collection name.", forged.message)
        val twice = onlyFault(query(Stage.Project(listOf(Named("x\ny", field("a")), Named("x\ny", field("b"))))))
        assertEquals("Two columns are named 'x?y' in the project stage (stage 1).", twice.message)
    }
}
