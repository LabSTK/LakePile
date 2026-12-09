package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
    fun printingParametersShowsTheirNamesAndNoValue() {
        val params = queryParamsOf("email" to "anna@example.org", "age" to 41)

        assertEquals("QueryParams(email, age)", params.toString())
        assertEquals("QueryParams()", QueryParams.Empty.toString())
    }
}
