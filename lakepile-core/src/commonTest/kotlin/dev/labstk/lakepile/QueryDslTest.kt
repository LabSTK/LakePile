package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Protects the builders of a query in Kotlin: each builds the model that its DamQL text stands
 * for, and nothing else.
 */
class QueryDslTest {
    @Test
    fun everyBuilderBuildsTheModelOfItsText() {
        for ((query, text) in QueryDslPairs.all) assertEquals(text, query.toDamql(inlineLiterals = true).text)
    }

    @Test
    fun aQueryBuiltInKotlinIsTheModelMadeByHand() {
        val built =
            query("workouts") {
                where { field("activity") eq "run" }
                sortByDesc(createdAt)
                limit(12)
            }

        val byHand =
            Query(
                "workouts",
                listOf(
                    Stage.Where(
                        Expr.Call("==", listOf(Expr.Field(listOf(PathStep.Name("activity"))), Expr.Literal(PileValue.Text("run")))),
                    ),
                    Stage.Sort(listOf(SortKey(Expr.Field(listOf(PathStep.Name("_createdAt"))), SortDirection.Descending))),
                    Stage.Limit(12),
                ),
            )
        assertEquals(byHand, built)
    }

    @Test
    fun anObjectIsNotTakenAsAValueAndTheFailureSaysToPassAParameter() {
        val failure =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("t") { where { field("route") eq pileObject { "name" to "river loop" } } }
            }

        assertEquals("An object cannot be written as a literal in a query.", failure.message)
        assertEquals("Pass it as a parameter, and give the value when the query runs.", failure.hint)
    }

    @Test
    fun anAggregateCannotBeBuiltIntoAnExpression() {
        val failure = assertFailsWith<LakePileException.InvalidQuery> { query("t") { summarize { "x" to sum(count()) } } }

        assertEquals("An aggregate cannot stand inside an expression.", failure.message)
        assertEquals(
            "Give the aggregate a column of its own in summarize, and compute with that column in a later stage.",
            failure.hint,
        )
    }

    @Test
    fun aStageBuiltWithNothingInItIsRefused() {
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { project { } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { summarize { by(field("a")) } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { sort { } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { extend { column(field("a")) } } }
    }

    @Test
    fun aGroupWrittenLikeAnAggregateInSummarizeIsRefusedBecauseItWouldBeDropped() {
        // "name" to … is how an aggregate gets its name. A group written the same way made a pair that nobody took.
        val dropped =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("workouts") {
                    summarize {
                        "sessions" to count()
                        "week" to bucket(createdAt, 1.weeks)
                    }
                }
            }
        assertEquals("invalid_query", dropped.code)
        assertEquals("The column 'week' in summarize is no aggregate, and it was not handed to by(…).", dropped.message)
        assertEquals("Put it in by(…): by(\"week\" to …).", dropped.hint)

        // The first one that is left over is named, also next to groups that were handed over.
        val second =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("workouts") {
                    summarize {
                        "sessions" to count()
                        by("week" to bucket(createdAt, 1.weeks))
                        "kind" to field("kind")
                        "late" to (field("hour") gt 20)
                    }
                }
            }
        assertEquals("The column 'kind' in summarize is no aggregate, and it was not handed to by(…).", second.message)

        // A value that is neither an aggregate nor an expression fails where it is written.
        val noColumn = assertFailsWith<LakePileException.InvalidQuery> { query("t") { summarize { "n" to 5 } } }
        assertEquals("The column 'n' in summarize is neither an aggregate nor an expression.", noColumn.message)
        assertEquals(
            "An aggregate is written \"n\" to count(). A group is an expression, handed to by(…): by(\"n\" to field(\"a\")).",
            noColumn.hint,
        )
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { summarize { "n" to "week" } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { summarize { "n" to null } } }
        assertFailsWith<LakePileException.InvalidQuery> {
            query("t") {
                summarize {
                    column(count())
                    by("n" to 5)
                }
            }
        }
    }

    @Test
    fun theGroupsOfSummarizeAreTheColumnsHandedToBy() {
        assertEquals(
            "from workouts\n| summarize sessions = count(), kilometers = sum(kilometers) by week = bucket(_createdAt, 1w)",
            query("workouts") {
                summarize {
                    "sessions" to count()
                    "kilometers" to sum(field("kilometers"))
                    by("week" to bucket(createdAt, 1.weeks))
                }
            }.toDamql(inlineLiterals = true).text,
        )
        // Several groups, a group that was made first and handed over later, and groups without names.
        assertEquals(
            "from t\n| summarize count() by week = bucket(_createdAt, 1w), late = hour > 20, a, b, kind = kind",
            query("t") {
                summarize {
                    val kind = "kind" to field("kind")
                    column(count())
                    by("week" to bucket(createdAt, 1.weeks), "late" to (field("hour") gt 20))
                    by(field("a"), field("b"))
                    by(kind)
                }
            }.toDamql(inlineLiterals = true).text,
        )
    }

    @Test
    fun aComparisonOfTheResultOfAndOrOrIsRefusedBecauseItIsWhatForgottenParenthesesBuild() {
        // Without parentheses Kotlin reads this as ((a eq 1) and b) gt 2, which would be a query that means something else.
        val failure =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("t") { where { field("a") eq 1 and field("b") gt 2 } }
            }

        assertEquals("A comparison is made of the result of 'and'.", failure.message)
        assertEquals(
            "Put each side of and and or in parentheses: (field(\"a\") eq 1) and (field(\"b\") gt 2). " +
                "To compare a condition on purpose, write it on the right-hand side.",
            failure.hint,
        )
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { where { field("a") ne 1 or field("b") ne 2 } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { where { field("a") eq 1 and field("b") contains "x" } } }
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { where { field("a") eq 1 or field("b") isIn listOf(1, 2) } } }

        // With the parentheses it is the query that was meant, and a condition can still be compared on purpose.
        assertEquals(
            "from t\n| where a == 1 and b > 2",
            query("t") { where { (field("a") eq 1) and (field("b") gt 2) } }.toDamql(inlineLiterals = true).text,
        )
        assertEquals(
            "from t\n| where done == (a and b)",
            query("t") { where { field("done") eq (field("a") and field("b")) } }.toDamql(inlineLiterals = true).text,
        )
        assertEquals(
            "from t\n| where a and b == c",
            query("t") { where { field("a") and (field("b") eq field("c")) } }.toDamql(inlineLiterals = true).text,
        )
    }

    private fun refusedWhere(condition: ExprScope.() -> Expr): LakePileException.InvalidQuery =
        assertFailsWith<LakePileException.InvalidQuery> { query("t") { where(condition) } }

    @Test
    fun aConditionOnALineOfItsOwnIsRefusedBecauseABlockGivesItsLastLineOnly() {
        // Kotlin takes the last line as the result of the block, and says nothing about the one in front of it.
        val dropped =
            refusedWhere {
                field("kind") eq "draft"
                field("owner") eq "ann"
            }
        assertEquals("invalid_query", dropped.code)
        assertEquals("A condition in the block is no part of its result: kind == :literal1.", dropped.message)
        assertEquals(
            "A block gives its last line. Join the lines with and: (field(\"a\") eq 1) and (field(\"b\") gt 2). " +
                "A condition that only one branch of an if uses is built inside that branch.",
            dropped.hint,
        )

        // Every way to build a condition, as the line that would be dropped.
        val lines: List<ExprScope.() -> Expr> =
            listOf(
                { not(field("a")) },
                { exists(field("a")) },
                { has(field("tags"), "race") },
                { call("exists", field("a")) },
                { field("a") and field("b") },
                { (field("a") eq 1) or (field("b") eq 2) },
                { field("a") contains "x" },
                { field("a") isIn listOf(1, 2) },
            )
        for (line in lines) {
            refusedWhere {
                line()
                field("owner") eq "ann"
            }
        }
        // Also when the last line is no condition, and when what is dropped lies in front of a condition that is used.
        refusedWhere {
            field("a") eq 1
            field("done")
        }
        refusedWhere {
            val used = field("b") eq 2
            field("a") eq 1
            used and (field("c") eq 3)
        }
    }

    @Test
    fun aConditionThatIsBuiltFirstAndUsedLaterIsPartOfTheResult() {
        fun text(condition: ExprScope.() -> Expr): String = query("t") { where(condition) }.toDamql(inlineLiterals = true).text

        assertEquals(
            "from t\n| where a == 1 and b > 2",
            text {
                val first = field("a") eq 1
                val second = field("b") gt 2
                first and second
            },
        )
        assertEquals(
            "from t\n| where a == 1 and not a == 1",
            text {
                val twice = field("a") eq 1
                twice and not(twice)
            },
        )
        // Inside a function, and inside a part of the model that is made by hand.
        assertEquals("from t\n| where if(a == 1, b, c)", text { ifElse(field("a") eq 1, field("b"), field("c")) })
        assertEquals(
            "from t\n| where a == 1 and b == 2",
            text { Expr.Call("and", listOf(field("a") eq 1, field("b") eq 2)) },
        )
    }

    @Test
    fun aConditionOutsideOfWhereIsRefusedBecauseItWouldGoIntoNoStage() {
        // Without the `where { }` around it the condition is built and dropped, and the query gives every row.
        val dropped =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("t") { field("kind") eq "draft" }
            }
        assertEquals("invalid_query", dropped.code)
        assertEquals("A condition was written outside where { … } and is no part of the query: kind == :literal1.", dropped.message)
        assertEquals(
            "Write it inside: where { field(\"a\") eq 1 }. A column needs a name: \"same\" to (field(\"a\") eq 1). " +
                "A condition that only one branch of an if uses is built inside that branch.",
            dropped.hint,
        )

        // Wherever in a query it stands, also next to stages that are whole.
        val blocks: List<QueryBuilder.() -> Unit> =
            listOf(
                {
                    where { field("owner") eq "ann" }
                    field("kind") eq "draft"
                    limit(5)
                },
                // The same condition once more, inside of where, does not make up for it.
                {
                    field("kind") eq "draft"
                    where { field("kind") eq "draft" }
                },
                {
                    extend {
                        "double" to field("a") * 2
                        field("kind") eq "draft"
                    }
                },
                {
                    project {
                        field("kind") eq "draft"
                        column(field("a"))
                    }
                },
                {
                    distinct {
                        column(field("a"))
                        exists(field("kind"))
                    }
                },
                {
                    summarize {
                        field("kind") eq "draft"
                        "n" to count()
                    }
                },
                {
                    sort {
                        asc(field("a"))
                        not(field("done"))
                    }
                },
            )
        for (block in blocks) {
            val failure = assertFailsWith<LakePileException.InvalidQuery> { query("t", block) }
            assertEquals("A condition was written outside where { … } and is no part of the query", failure.message.substringBefore(':'))
        }
    }

    @Test
    fun aConditionThatIsBuiltInFrontOfTheStageThatUsesItIsPartOfTheQuery() {
        fun text(block: QueryBuilder.() -> Unit): String =
            query("t", block)
                .toDamql(inlineLiterals = true)
                .text
                .removePrefix("from t\n| ")
                .replace("\n| ", " | ")

        // Handed over as it is, and inside a larger condition of a block of its own.
        assertEquals(
            "where a == 1 | where b > 2 and not a == 1",
            text {
                val first = field("a") eq 1
                where(first)
                where { (field("b") gt 2) and not(first) }
            },
        )
        assertEquals(
            "extend x = a == 1 | project b == 2, c | distinct c == 3",
            text {
                val extended = field("a") eq 1
                extend { "x" to extended }
                val projected = field("b") eq 2
                project(projected, field("c"))
                val distinct = field("c") eq 3
                distinct { column(distinct) }
            },
        )
        // Conditions made in the block of a stage, as its columns, its groups, its arguments and its keys.
        assertEquals(
            "summarize n = count(a == 1) by b = b == 2, exists(c) | sort b == 2 asc, exists(c) desc",
            text {
                summarize {
                    val counted = field("a") eq 1
                    "n" to count(counted)
                    by("b" to (field("b") eq 2))
                    by(exists(field("c")))
                }
                sort {
                    val key = field("b") eq 2
                    asc(key)
                    desc(exists(field("c")))
                }
            },
        )
        assertEquals("sort a == 1 desc", text { sortByDesc(field("a") eq 1) })
    }

    @Test
    fun aComparisonOfAComparisonIsRefusedBecauseComparisonsDoNotChain() {
        // `kind ne "draft" ne "sent"` is (kind != "draft") != "sent" to Kotlin, which is true for every row.
        val failure = refusedWhere { field("kind") ne "draft" ne "sent" }

        assertEquals("A comparison is made of the result of '!='.", failure.message)
        assertEquals(
            "Comparisons do not chain. Write each one whole and join them: (field(\"a\") gte 1) and (field(\"a\") lte 10). " +
                "To compare a condition on purpose, write it on the right-hand side.",
            failure.hint,
        )
        refusedWhere { field("km") gte 1 lte 10 }
        refusedWhere { field("a") contains "x" eq true }

        assertEquals(
            "from t\n| where done == (a == 1)",
            query("t") { where { field("done") eq (field("a") eq 1) } }.toDamql(inlineLiterals = true).text,
        )
    }

    @Test
    fun anAggregateOnALineOfItsOwnInSummarizeIsRefusedBecauseItWouldBeDropped() {
        val dropped =
            assertFailsWith<LakePileException.InvalidQuery> {
                query("t") {
                    summarize {
                        "n" to count()
                        sum(field("km"))
                        by(field("kind"))
                    }
                }
            }

        assertEquals("invalid_query", dropped.code)
        assertEquals("The aggregate 'sum' in summarize went into no column.", dropped.message)
        assertEquals("Give it a name: \"total\" to sum(…). Or add it without one: column(sum(…)).", dropped.hint)

        // One that is made first and named later is used.
        assertEquals(
            "from t\n| summarize n = count()",
            query("t") {
                summarize {
                    val rows = count()
                    "n" to rows
                }
            }.toDamql(inlineLiterals = true).text,
        )
    }
}
