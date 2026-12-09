package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.parameterNames
import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import dev.labstk.lakepile.testkit.withValues
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Protects the way a query travels. A query built in Kotlin reaches a server as the text the
 * printer writes, so for every query that can be made, that text must read back as the same
 * query: with its values in place, and with its values lifted out and given back.
 */
class QueryRoundTripTest {
    private fun read(text: String): Query {
        val result = parseQuery(text, null, QueryLimits.Default, recordsOnly = false)
        // Diagnostics of the checks are fine here: a generated query need not make sense. It must read.
        return assertNotNull(result.query, "the text does not read as a query: ${result.diagnostics}\n$text")
    }

    @Test
    fun aQueryPrintedWithItsValuesInPlaceReadsBackAsTheSameQuery() =
        runTest {
            checkProperty(seed = 20261209, generator = PileGenerators.query(), iterations = 500) { query ->
                val text = query.toDamql(inlineLiterals = true).text

                assertEquals(query, read(text), "the query read from this text is another one:\n$text")
            }
        }

    @Test
    fun aQueryPrintedWithItsValuesLiftedReadsBackAsTheSameQueryOnceTheValuesAreGivenBack() =
        runTest {
            checkProperty(seed = 4711, generator = PileGenerators.query(), iterations = 500) { query ->
                val damql = query.toDamql()
                val inPlace = query.toDamql(inlineLiterals = true).text

                assertEquals(
                    query,
                    read(damql.text).withValues(damql.params),
                    "the lifted text of this query reads as another one:\n$inPlace",
                )
                val own = parameterNames(query)
                assertTrue(damql.params.names.none { it in own }, "a lifted value took the name of a parameter of the query:\n$inPlace")
            }
        }

    @Test
    fun theTextOfAQueryIsTheTextOfTheQueryReadFromIt() =
        runTest {
            checkProperty(seed = 31337, generator = PileGenerators.query(), iterations = 500) { query ->
                val inPlace = query.toDamql(inlineLiterals = true).text
                val lifted = query.toDamql().text

                assertEquals(inPlace, read(inPlace).toDamql(inlineLiterals = true).text)
                assertEquals(lifted, read(lifted).toDamql().text, "printed again, the lifted text of this query changed:\n$inPlace")
            }
        }

    @Test
    fun printingAQueryPutsNoneOfItsValuesIntoTheText() =
        runTest {
            checkProperty(seed = 99, generator = PileGenerators.query(), iterations = 300) { query ->
                // A query with every value lifted out prints the same text again: there is nothing left to lift.
                val lifted = query.toDamql()
                val again = read(lifted.text).toDamql()

                assertTrue(again.params.isEmpty(), "the lifted text still holds a value:\n${lifted.text}")
            }
        }
}
