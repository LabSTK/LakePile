package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.damql.parseCondition
import dev.labstk.lakepile.damql.parseQuery
import dev.labstk.lakepile.queryParamsOf
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects the reading of DamQL against hostile text. Whatever the text is, the reader gives a
 * query or one diagnostic, and never anything else: an exception, a hang or an exhausted stack
 * is a finding. A query that comes out is printed and read again, and must be the same query,
 * with its values in place and with its values lifted out. The text is read once more with a few
 * parameters given, so that the check of the parameters it uses is walked: that gives the same
 * query, and diagnostics that are bounded and in the order of the text.
 *
 * The target calls the reader itself, without the net of `DamQL.parse`, which would turn a
 * fault of the reader into a diagnostic and hide it.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class DamqlParserFuzzTest {
    // The canonical text of a query can be longer than the text it was read from, and is read without the limits in its way.
    private val generous =
        QueryLimits(
            textBytes = QueryLimits.MAX_TEXT_BYTES,
            nestingDepth = QueryLimits.MAX_NESTING_DEPTH,
            stages = QueryLimits.MAX_STAGES,
        )

    // What a caller hands over next to a text. A parameter that the text uses and that is not among these is reported,
    // with the nearest of these names when one is near.
    private val given = queryParamsOf("p" to 1, "activity" to "run", "since" to 7, "types" to listOf("run", "bike"))

    @FuzzTest
    fun readsAQueryOrRefusesTheText(data: ByteArray) {
        val text = textOf(data)

        val result = parseQuery(text, null, QueryLimits.Default, recordsOnly = false)

        inside(text, result.diagnostics)
        val query = result.query
        if (query == null) {
            assertEquals(1, result.diagnostics.size, "a text that is no query has one diagnostic")
        } else {
            val inPlace = query.toDamql(inlineLiterals = true).text
            assertEquals(query, parseQuery(inPlace, null, generous, recordsOnly = false).query, "the canonical text reads as another query")
            val lifted = query.toDamql()
            assertEquals(lifted.text, parseQuery(lifted.text, lifted.params, generous, recordsOnly = false).query?.toDamql()?.text)
            assertEquals(lifted.text, query.toString())
            query.validate(lifted.params)
        }

        val withParameters = parseQuery(text, given, QueryLimits.Default, recordsOnly = false)
        inside(text, withParameters.diagnostics)
        assertEquals(query, withParameters.query, "the parameters that are given change what a text reads as")

        val condition = parseCondition(text, null, QueryLimits.Default)
        inside(text, condition.diagnostics)
        if (condition.expression == null) assertEquals(1, condition.diagnostics.size, "a text that is no condition has one diagnostic")
        val conditionWithParameters = parseCondition(text, given, QueryLimits.Default)
        inside(text, conditionWithParameters.diagnostics)
        assertEquals(condition.expression, conditionWithParameters.expression)
    }

    private fun inside(
        text: String,
        diagnostics: List<Diagnostic>,
    ) {
        assertTrue(diagnostics.size <= MOST_DIAGNOSTICS, "more than $MOST_DIAGNOSTICS diagnostics came back")
        var previous = 0
        for (diagnostic in diagnostics) {
            val start = diagnostic.start
            val end = diagnostic.end
            assertTrue(
                start != null && end != null && start >= 0 && end >= start && end <= text.length,
                "a diagnostic lies outside the text",
            )
            assertTrue(start >= previous, "the diagnostics are not in the order of the text")
            previous = start
        }
    }

    private companion object {
        /** The most diagnostics one reading gives back. */
        const val MOST_DIAGNOSTICS = 100
    }
}
