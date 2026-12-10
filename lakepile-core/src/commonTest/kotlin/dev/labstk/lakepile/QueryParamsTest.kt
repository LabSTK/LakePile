package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Protects the parameters of a query: what a name is, that a value is any value, and that printing shows no value. */
class QueryParamsTest {
    @Test
    fun aParameterHoldsAnyValueUnderItsName() {
        val params = queryParamsOf("activity" to "run", "limits" to pileObject { "low" to 1 }, "nothing" to null)

        assertEquals(PileValue.Text("run"), params["activity"])
        assertEquals(pileObject { "low" to 1 }, params["limits"])
        assertEquals(PileValue.Null, params["nothing"])
        assertNull(params["missing"])
        assertEquals(setOf("activity", "limits", "nothing"), params.names)
        assertFalse(params.isEmpty())
        assertTrue(QueryParams.Empty.isEmpty())
        assertEquals(QueryParams.Empty, queryParamsOf())
        assertEquals(queryParamsOf("a" to 1, "b" to 2), queryParamsOf("b" to 2, "a" to 1))
    }

    @Test
    fun aParameterNameIsAnIdentifierAndIsGivenOnce() {
        val notAName = assertFailsWith<LakePileException.InvalidQuery> { queryParamsOf("my activity" to "run") }
        assertEquals("'my activity' cannot be the name of a parameter.", notAName.message)
        assertFailsWith<LakePileException.InvalidQuery> { queryParamsOf(":activity" to "run") }

        val twice = assertFailsWith<LakePileException.InvalidQuery> { queryParamsOf("activity" to "run", "activity" to "bike") }
        assertEquals("The parameter 'activity' is given twice.", twice.message)
    }

    @Test
    fun theNamesOfTheParametersCannotBeChangedThroughACast() {
        val given = queryParamsOf("b" to 2, "a" to 1, "c" to 3)
        // The parameters of a printed query: the values that were lifted out of its text.
        val lifted = Query("events", listOf(Stage.Where(Expr.Literal(PileValue.Bool(true))))).toDamql().params

        for (params in listOf(given, lifted)) {
            val names = params.names.toList()
            assertFails { (params.names as MutableSet<*>).clear() }
            assertFails { (params.names as MutableSet<*>).remove(names.first()) }
            assertFails { (params.names as MutableSet<String>).add("more") }
            assertFails {
                val each = (params.names as MutableSet<*>).iterator()
                each.next()
                each.remove()
            }
            assertEquals(names, params.names.toList())
            assertFalse(params.isEmpty())
            for (name in names) assertNotNull(params[name], name)
        }
        // The names stay in the order they were given, and are a set like any other.
        assertEquals(listOf("b", "a", "c"), given.names.toList())
        assertEquals(setOf("a", "b", "c"), given.names)
        assertEquals(given.names, setOf("a", "b", "c"))
        assertEquals(setOf("a", "b", "c").hashCode(), given.names.hashCode())
        assertTrue("a" in given.names)
        assertFalse("d" in given.names)
        assertEquals(listOf("literal1"), lifted.names.toList())
        assertTrue(QueryParams.Empty.names.isEmpty())
    }

    @Test
    fun printingParametersShowsTheirNamesAndNoValue() {
        val params = queryParamsOf("email" to "anna@example.org", "age" to 41)

        assertEquals("QueryParams(email, age)", params.toString())
        assertEquals("QueryParams()", QueryParams.Empty.toString())
    }
}
