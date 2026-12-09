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
}
