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
}
