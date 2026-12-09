package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.QueryLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Protects the reader against text made to exhaust it: a text that is too long, nested too
 * deep or has too many stages gives a diagnostic. It never gives an exhausted stack or a large
 * allocation.
 */
class DamqlLimitsTest {
    private fun only(
        text: String,
        limits: QueryLimits = QueryLimits.Default,
    ): Diagnostic {
        val result = DamQL.parse(text, limits = limits)
        assertNull(result.query, "a query came back")
        return result.diagnostics.single()
    }

    private fun reads(
        text: String,
        limits: QueryLimits = QueryLimits.Default,
    ) {
        val result = DamQL.parse(text, limits = limits)
        assertEquals(emptyList(), result.diagnostics)
        assertNotNull(result.query)
    }

    @Test
    fun aTextLongerThanTheLimitIsNotRead() {
        val limits = QueryLimits(textBytes = 32)
        val exactly = "from events | where a == \"12345\""
        assertEquals(32, exactly.length)

        reads(exactly, limits)
        val fault = only("$exactly ", limits)
        assertEquals("query_too_long", fault.code)
        assertEquals("The query text is longer than 32 bytes.", fault.message)
        assertEquals("Pass long lists of values as a parameter. The limit is textBytes, at most 1048576.", fault.hint)
        assertEquals(0, fault.start)
        assertEquals(33, fault.end)
    }

    @Test
    fun theLengthOfATextIsCountedInBytesOfUtf8() {
        val limits = QueryLimits(textBytes = 32)

        // 24 characters that take one byte each, and three that take two.
        reads("from events // żółw is fine", QueryLimits(textBytes = 30))
        assertEquals("query_too_long", only("from events // żółw is fine", QueryLimits(textBytes = 29)).code)
        // An emoji is two units of a string and four bytes.
        reads("from e // " + "😀".repeat(5), limits)
        assertEquals("query_too_long", only("from e // " + "😀".repeat(6), limits).code)
    }

    @Test
    fun theDefaultLimitIs64KibibytesAndTheDefaultDepth64() {
        val filler = "// " + "x".repeat(65536 - 3 - 12) + "\n"
        val atTheLimit = filler + "from events"
        assertEquals(65536, atTheLimit.length)

        reads(atTheLimit)
        assertEquals("query_too_long", only(" $atTheLimit").code)
        reads("where " + "not ".repeat(63) + "a")
        assertEquals("query_too_deep", only("where " + "not ".repeat(64) + "a").code)
    }

    @Test
    fun parenthesesNestedDeeperThanTheLimitAreADiagnosticAndNotAnExhaustedStack() {
        val limits = QueryLimits(nestingDepth = 5)

        // Parentheses are no levels of an expression. What bounds them is twice the limit on levels.
        reads("where " + "(".repeat(10) + "a" + ")".repeat(10), limits)
        val fault = only("where " + "(".repeat(11) + "a" + ")".repeat(11), limits)
        assertEquals("query_too_deep", fault.code)
        assertEquals(
            "Parentheses, lists and calls are nested more than 10 deep in the where stage, at line 1, column 17.",
            fault.message,
        )
        assertEquals("No query needs that many. The limit is twice nestingDepth, which is at most 128.", fault.hint)

        val levels = only("where not not not not not a", limits)
        assertEquals("An expression is nested more than 5 levels deep in the where stage, at line 1, column 7.", levels.message)
        assertEquals(
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "The limit is nestingDepth, at most 128.",
            levels.hint,
        )

        val hostile = QueryLimits(textBytes = QueryLimits.MAX_TEXT_BYTES, nestingDepth = QueryLimits.MAX_NESTING_DEPTH)
        assertEquals("query_too_deep", only("where " + "(".repeat(500_000), hostile).code)
        assertEquals("query_too_deep", only("where " + "[".repeat(500_000), hostile).code)
        assertEquals("query_too_deep", only("where " + "not ".repeat(200_000) + "a", hostile).code)
        assertEquals("query_too_deep", only("where " + "-".repeat(500_000) + "a", hostile).code)
        assertEquals("query_too_deep", only("where " + "f(".repeat(300_000), hostile).code)
        assertEquals("query_too_deep", only("where a" + " and a".repeat(100_000), hostile).code)
        assertEquals("query_too_deep", only("where a" + " + 1".repeat(100_000), hostile).code)
    }

    @Test
    fun everyKindOfNestingCountsTowardsTheDepth() {
        val limits = QueryLimits(nestingDepth = 4)

        reads("where not not not a", limits)
        assertEquals("query_too_deep", only("where not not not not a", limits).code)
        reads("where - - -a", limits)
        assertEquals("query_too_deep", only("where - - - -a", limits).code)
        reads("where lower(upper(trim(a)))", limits)
        assertEquals("query_too_deep", only("where lower(upper(trim(abs(a))))", limits).code)
        reads("where a in [[[1]]]", QueryLimits(nestingDepth = 5))
        assertEquals("query_too_deep", only("where a in [[[1]]]", limits).code)
        reads("where a and b and c and d", limits)
        assertEquals("query_too_deep", only("where a and b and c and d and e", limits).code)
        reads("where a + 1 + 2 + 3", limits)
        assertEquals("query_too_deep", only("where a + 1 + 2 + 3 + 4", limits).code)
        reads("where a and (b and (c and d))", limits)
        assertEquals("query_too_deep", only("where a and (b and (c and (d and e)))", limits).code)
        reads("where ((((((a)))))) and b", limits)
        reads("project lower(upper(trim(a)))", limits)
        reads("summarize sum(lower(upper(a)))", limits)
        assertEquals("query_too_deep", only("summarize sum(lower(upper(trim(a))))", limits).code)
        assertEquals("query_too_deep", only("sort lower(upper(trim(abs(a))))", limits).code)
    }

    @Test
    fun aQueryAtTheHardestLimitsIsStillRead() {
        val limits = QueryLimits(nestingDepth = QueryLimits.MAX_NESTING_DEPTH)

        reads("where " + "(".repeat(256) + "a" + ")".repeat(256), limits)
        reads("where " + "not ".repeat(127) + "a", limits)
        reads("where " + "[".repeat(127) + "]".repeat(127), limits)
        reads("where a" + " and a".repeat(127), limits)
        assertEquals("query_too_deep", only("where " + "(".repeat(257) + "a" + ")".repeat(257), limits).code)
        assertEquals("query_too_deep", only("where " + "not ".repeat(128) + "a", limits).code)
        assertEquals("query_too_deep", only("where " + "[".repeat(128) + "]".repeat(128), limits).code)
        assertEquals("query_too_deep", only("where a in " + "[".repeat(127) + "]".repeat(127), limits).code)
        assertEquals("query_too_deep", only("where a" + " and a".repeat(128), limits).code)
    }

    @Test
    fun moreStagesThanTheLimitAreADiagnostic() {
        val limits = QueryLimits(stages = 3)

        reads("from e | limit 1 | limit 2 | limit 3", limits)
        val fault = only("from e | limit 1 | limit 2 | limit 3 | limit 4", limits)
        assertEquals("too_many_stages", fault.code)
        assertEquals("The query has more than 3 stages, at line 1, column 40.", fault.message)
        assertEquals("Do the work in fewer stages. The limit is stages, at most 256.", fault.hint)

        reads("from e" + " | limit 1".repeat(64))
        assertEquals("too_many_stages", only("from e" + " | limit 1".repeat(65)).code)
        val hostile = QueryLimits(textBytes = QueryLimits.MAX_TEXT_BYTES, stages = QueryLimits.MAX_STAGES)
        reads("limit 1" + " | limit 1".repeat(255), hostile)
        assertEquals("too_many_stages", only("limit 1" + " | limit 1".repeat(100_000), hostile).code)
    }

    @Test
    fun aConditionOnItsOwnIsHeldToTheSameLimits() {
        val limits = QueryLimits(textBytes = 16, nestingDepth = 3)

        assertEquals(
            "query_too_long",
            DamQL
                .parseFilter("a == 1 and b == 2", limits = limits)
                .diagnostics
                .single()
                .code,
        )
        assertEquals(
            "query_too_deep",
            DamQL
                .parseFilter("not not not a", limits = limits)
                .diagnostics
                .single()
                .code,
        )
        assertEquals(emptyList(), DamQL.parseFilter("not not a", limits = limits).diagnostics)
    }
}
